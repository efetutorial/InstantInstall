package instantinstall.inspection;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BinaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipInputStream;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import modinjector.mods.ModReader;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import net.fabricmc.loader.impl.metadata.NestedJarEntry;
import net.fabricmc.loader.impl.metadata.ParseMetadataException;

/** A downloaded jar. */
public record ModFile(String name, byte[] content, LoaderModMetadata metadata, List<ModFile> nested, Support support, boolean changesWorld) {

	/** Of a jar and of all that is in it. No mod is close to it, and the game usually has only 2-4 GB of memory. */
	public static final long MAX_SIZE = 512 * 1024 * 1024;

	private static final Gson gson = new Gson();
	private static final Map<String, Support> knownMods = readKnownMods();

	/** Blocks, items, entities and everything else that is saved in the world has files in these folders. */
	private static final Pattern WORLD_CONTENT = Pattern.compile(
			"(assets/[^/]+/(blockstates|items)|data/[^/]+/(dimension|dimension_type|enchantment|loot_table|worldgen))/.+\\.json"
	);

	public static ModFile read(String name, byte[] content) throws IOException {
		return read(name, content, unpack(name, content, MAX_SIZE), MAX_SIZE);
	}

	/** @param limit - for the size of the files together with those of the nested jars */
	private static ModFile read(String name, byte[] content, Map<String, byte[]> files, long limit) throws IOException {
		long left = limit - files.values().stream().mapToLong(file -> file.length).sum();
		LoaderModMetadata metadata = readMetadata(files.get("fabric.mod.json"), name);
		List<ModFile> nested = new ArrayList<>();
		for (NestedJarEntry jar : metadata.getJars()) {
			byte[] file = files.get(jar.getFile());
			if (file == null) continue;
			Map<String, byte[]> inside = unpack(jar.getFile(), file, left);
			if (inside.containsKey("fabric.mod.json")) nested.add(read(jar.getFile(), file, inside, left)); // Fabric ignores the others too
		}
		return new ModFile(name, content, metadata, nested, inspect(metadata, nested, files), changesWorld(metadata, files));
	}

	/** A small archive can unpack to more than fits into the memory. */
	private static Map<String, byte[]> unpack(String name, byte[] jar, long limit) throws IOException {
		long size = 0;
		try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(jar))) {
			while (zip.getNextEntry() != null) {
				size += zip.skip(limit - size);
				if (size >= limit) throw new IOException(name + " is too big");
			}
		}
		return ModReader.readJar(jar);
	}

	/** @param json - null if the jar has no metadata */
	public static LoaderModMetadata readMetadata(byte[] json, String name) throws IOException {
		if (json == null) throw new IOException(name + " is not a Fabric mod");
		try {
			return ModReader.readMetadata(json, name);
		} catch (ParseMetadataException e) {
			throw new IOException(name + " has broken metadata", e);
		}
	}

	/**
	 * Whether a running game can go on without the mods from this file and take them back later. What they do at startup has happened already,
	 * but objects of the open world must not miss anything.
	 *
	 * @param ids - other mods inside the file stay
	 */
	public boolean isSwitchable(Set<String> ids) {
		if (ids.contains(id()) && changesWorld) return false;
		return nested.stream().allMatch(mod -> mod.isSwitchable(ids));
	}

	public String id() {
		return metadata.getId();
	}

	public boolean isLoaded() {
		return FabricLoader.getInstance().isModLoaded(id());
	}

	public boolean hasId(String id) {
		return Compatibility.hasId(metadata, id);
	}

	/** Fabric does not start with another mod that has the id of the game or of Java. */
	public boolean replacesGame() {
		return FabricLoader.getInstance().getAllMods().stream().map(ModContainer::getMetadata).filter(mod -> mod.getType().equals("builtin"))
				.anyMatch(game -> mods().anyMatch(mod -> Compatibility.hasId(mod, game.getId())));
	}

	/** This mod and the ones inside its jar. */
	public Stream<ModMetadata> mods() {
		return Stream.concat(Stream.of(metadata), nested.stream().flatMap(ModFile::mods));
	}

	private static Support inspect(LoaderModMetadata metadata, List<ModFile> nested, Map<String, byte[]> files) {
		Support known = knownMods.get(metadata.getId()); // tried in a game, rules can be too strict or miss something
		Support own = known != null ? known : inspect(metadata, files);
		return nested.stream().filter(mod -> !mod.isLoaded()).map(ModFile::support).reduce(own, BinaryOperator.maxBy(Comparator.naturalOrder()));
	}

	private static Support inspect(LoaderModMetadata metadata, Map<String, byte[]> files) {
		if (extendsEnums(files.get(metadata.getClassTweaker()))) return Support.RESTART;
		return files.entrySet().stream().map(file -> inspect(file.getKey(), file.getValue())).max(Comparator.naturalOrder()).orElse(Support.ANY_TIME);
	}

	private static Support inspect(String path, byte[] content) {
		if (WORLD_CONTENT.matcher(path).matches()) return Support.WORLD_CLOSED;
		return path.endsWith(".class") ? MixinInspector.inspect(content) : Support.ANY_TIME;
	}

	private static boolean changesWorld(LoaderModMetadata metadata, Map<String, byte[]> files) {
		Support known = knownMods.get(metadata.getId());
		if (known != null) return known == Support.RESTART; // the others came back into an open world
		return files.entrySet().stream().anyMatch(file -> WORLD_CONTENT.matcher(file.getKey()).matches()
				|| file.getKey().endsWith(".class") && MixinInspector.changesWorld(file.getValue()));
	}

	/** Constants of a loaded enum can't be changed. */
	private static boolean extendsEnums(byte[] accessWidener) {
		return accessWidener != null && new String(accessWidener, StandardCharsets.UTF_8).contains("extend-enum");
	}

	private static Map<String, Support> readKnownMods() {
		var stream = Objects.requireNonNull(ModFile.class.getResourceAsStream("/known_mods.json"));
		return gson.fromJson(new InputStreamReader(stream, StandardCharsets.UTF_8), new TypeToken<>() {});
	}
}
