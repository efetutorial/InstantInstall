package modinjector.mods;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.discovery.ModCandidateImpl;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import net.fabricmc.loader.impl.metadata.DependencyOverrides;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import net.fabricmc.loader.impl.metadata.ModMetadataParser;
import net.fabricmc.loader.impl.metadata.NestedJarEntry;
import net.fabricmc.loader.impl.metadata.ParseMetadataException;
import net.fabricmc.loader.impl.metadata.VersionOverrides;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

public final class ModReader {

	/** Loom adds it to the metadata that it makes for an ordinary Java library inside a mod. */
	private static final String LIBRARY_MARK = "fabric-loom:generated";

	/**
	 * A mixin config.
	 *
	 * @param parent - name of the config whose settings it inherits, null if there is none
	 */
	public record ConfigFile(String content, String modId, String parent) {}

	/** Bytecode of the loaded mods and their mixin configs by name. */
	public record Code(Map<String, ConfigFile> configs, List<byte[]> mixins, List<byte[]> classes) {

		public Code() {
			this(new LinkedHashMap<>(), new ArrayList<>(), new ArrayList<>());
		}
	}

	/** Reads root jars and their nested jars, skipping nested ones whose id or provides is already taken. */
	public static Map<ModCandidateImpl, Map<String, byte[]>> readMods(List<byte[]> jars) throws Exception {
		EnvType environment = FabricLoaderImpl.INSTANCE.getEnvironmentType();
		List<Map<String, byte[]>> rootFiles = new ArrayList<>(jars.size());
		Set<String> rootIds = new HashSet<>();
		for (byte[] jar : jars) {
			Map<String, byte[]> files = readJar(jar);
			rootFiles.add(files);
			byte[] json = files.get("fabric.mod.json");
			if (json == null) continue;
			LoaderModMetadata metadata = readMetadata(json, "injected mod");
			if (metadata.loadsInEnvironment(environment)) rootIds.add(metadata.getId());
		}
		Map<ModCandidateImpl, Map<String, byte[]>> mods = new LinkedHashMap<>();
		for (int i = 0; i < jars.size(); i++) readMod(jars.get(i), rootFiles.get(i), "injected mod", true, rootIds, mods);
		return mods;
	}

	/** @return null if there is nothing to load */
	private static ModCandidateImpl readMod(byte[] jar, Map<String, byte[]> files, String name, boolean isRoot,
			Set<String> rootIds, Map<ModCandidateImpl, Map<String, byte[]>> mods) throws Exception {
		FabricLoaderImpl loader = FabricLoaderImpl.INSTANCE;
		if (!files.containsKey("fabric.mod.json")) {
			System.out.println("[Injector] No fabric.mod.json in " + name);
			return null;
		}
		LoaderModMetadata metadata = readMetadata(files.get("fabric.mod.json"), name);
		if (!metadata.loadsInEnvironment(loader.getEnvironmentType())) return null;
		boolean isTaken = isLoaded(metadata.getId(), mods) || !isRoot && (rootIds.contains(metadata.getId())
				|| metadata.getProvides().stream().anyMatch(id -> rootIds.contains(id) || isLoaded(id, mods)));
		if (isTaken) {
			System.out.println("[Injector] " + metadata.getId() + " is already loaded");
			return null;
		}

		List<ModCandidateImpl> nestedMods = new ArrayList<>();
		for (NestedJarEntry nested : metadata.getJars()) {
			byte[] content = files.get(nested.getFile());
			ModCandidateImpl mod = content == null ? null : readMod(content, readJar(content), nested.getFile(), false, rootIds, mods);
			if (mod != null) nestedMods.add(mod);
		}
		Path path = Files.createTempFile("fabric-" + metadata.getId() + "-", ".jar"); // Fabric reads mod resources only from the disk
		path.toFile().deleteOnExit();
		Files.write(path, jar);
		Constructor<?> constructor = ModCandidateImpl.class.getDeclaredConstructors()[0];
		constructor.setAccessible(true);
		List<Path> paths = List.of(path);
		ModCandidateImpl mod = (ModCandidateImpl) constructor.newInstance(isRoot ? paths : null, isRoot ? null : name, -1L, metadata, false, nestedMods);
		mod.setPaths(paths);
		for (ModCandidateImpl nested : nestedMods) nested.getParentMods().add(mod);
		mods.put(mod, files);
		return mod;
	}

	private static boolean isLoaded(String id, Map<ModCandidateImpl, Map<String, byte[]>> mods) {
		return FabricLoaderImpl.INSTANCE.isModLoaded(id) || mods.keySet().stream().anyMatch(mod -> hasId(mod, id));
	}

	public static LoaderModMetadata readMetadata(byte[] json, String name) throws ParseMetadataException {
		return ModMetadataParser.parseMetadata(
				new ByteArrayInputStream(json), name, Collections.emptyList(),
				new VersionOverrides(), new DependencyOverrides(FabricLoaderImpl.INSTANCE.getConfigDir()), false
		);
	}

	private static boolean hasId(ModCandidateImpl mod, String id) {
		return mod.getId().equals(id) || mod.getMetadata().getProvides().contains(id);
	}

	public static Map<String, byte[]> readJar(byte[] jar) throws IOException {
		Map<String, byte[]> files = new LinkedHashMap<>();
		try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(jar))) {
			for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) if (!entry.isDirectory()) files.put(entry.getName(), zip.readAllBytes());
		}
		return files;
	}

	/** A mixin is a class with @Mixin listed in a config for this environment. If the config has a plugin, the list may be incomplete. */
	public static void sortClasses(ModCandidateImpl mod, Map<String, byte[]> files, Code code) {
		if (mod.getMetadata().containsCustomValue(LIBRARY_MARK)) { // knows nothing about the game, so Fabric can load what is needed of it
			mod.getPaths().forEach(FabricLauncherBase.getLauncher()::addToClassPath);
			return;
		}
		for (Path path : mod.getPaths()) ModResources.addJar(path, files.keySet());
		EnvType environment = FabricLoaderImpl.INSTANCE.getEnvironmentType();
		Set<String> listed = new HashSet<>(), plugged = new HashSet<>();
		for (String name : withParents(mod.getMetadata().getMixinConfigs(environment), files)) {
			if (!files.containsKey(name)) throw new IllegalStateException("No mixin config " + name + " in " + mod.getId());
			String content = new String(files.get(name), StandardCharsets.UTF_8);
			JsonObject config = new Gson().fromJson(content, JsonObject.class);
			code.configs.put(name, new ConfigFile(content, mod.getId(), parentOf(content)));

			String folder = config.get("package") instanceof JsonPrimitive pkg && pkg.isString() ? pkg.getAsString().replace('.', '/') + "/" : "";
			if (config.get("plugin") instanceof JsonPrimitive) plugged.add(folder);
			for (String list : new String[] {"mixins", environment == EnvType.CLIENT ? "client" : "server"}) {
				if (config.get(list) instanceof JsonArray entries) {
					for (JsonElement mixin : entries) {
						if (mixin instanceof JsonPrimitive entry && entry.isString()) listed.add(folder + entry.getAsString().replace('.', '/'));
					}
				}
			}
		}

		Map<String, byte[]> classFiles = new LinkedHashMap<>();
		Set<String> allMixins = new HashSet<>(), activeMixins = new HashSet<>();
		for (Map.Entry<String, byte[]> file : files.entrySet()) {
			String name = file.getKey();
			if (!isSkippedMeta(name) && !name.equals("fabric.mod.json")) ModResources.add(mod.getId(), name, file.getValue());
			if (!name.endsWith(".class") || name.startsWith("META-INF/") || name.endsWith("module-info.class")) continue;
			name = name.substring(0, name.length() - ".class".length());
			ModClasses.setOwner(name, mod.getId());
			if (isMixin(file.getValue())) {
				allMixins.add(name);
				if (listed.contains(name) || plugged.stream().anyMatch(name::startsWith)) {
					activeMixins.add(name);
					code.mixins.add(file.getValue());
				}
			} else {
				classFiles.put(name, file.getValue());
			}
		}
		for (Map.Entry<String, byte[]> entry : classFiles.entrySet()) {
			if (!isSkippedMixinInner(entry.getKey(), allMixins, activeMixins)) code.classes.add(entry.getValue());
		}
	}

	/** Inner classes of inactive mixins and anonymous/local classes of any mixin are not loaded as ordinary mod classes. */
	private static boolean isSkippedMixinInner(String name, Set<String> allMixins, Set<String> activeMixins) {
		for (int dollar = name.lastIndexOf('$'); dollar > 0; dollar = name.lastIndexOf('$', dollar - 1)) {
			String outer = name.substring(0, dollar);
			if (!allMixins.contains(outer)) continue;
			if (!activeMixins.contains(outer)) return true;
			if (dollar + 1 < name.length() && Character.isDigit(name.charAt(dollar + 1))) return true;
		}
		return false;
	}

	private static boolean isSkippedMeta(String name) {
		if (!name.startsWith("META-INF/")) return false;
		return name.equals("META-INF/MANIFEST.MF") || name.startsWith("META-INF/jars/")
				|| name.endsWith(".SF") || name.endsWith(".DSA") || name.endsWith(".RSA") || name.endsWith(".EC");
	}

	/** Configs can inherit settings of another one, it gets before them. */
	private static Set<String> withParents(Collection<String> configs, Map<String, byte[]> files) {
		Set<String> result = new LinkedHashSet<>();
		for (String config : configs) {
			Deque<String> chain = new ArrayDeque<>();
			for (String name = config; name != null && !chain.contains(name); ) {
				chain.push(name);
				name = files.containsKey(name) ? parentOf(new String(files.get(name), StandardCharsets.UTF_8)) : null;
			}
			result.addAll(chain);
		}
		return result;
	}

	private static String parentOf(String config) {
		JsonElement parent = new Gson().fromJson(config, JsonObject.class).get("parent");
		return parent == null || parent.isJsonNull() ? null : parent.getAsString();
	}

	public static boolean isMixin(byte[] bytecode) {
		ClassNode node = new ClassNode();
		new ClassReader(bytecode).accept(node, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG);
		if (node.invisibleAnnotations == null) return false;
		return node.invisibleAnnotations.stream().anyMatch(annotation -> annotation.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;"));
	}
}
