package hotload.inspection;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BinaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import modinjector.mods.ModReader;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import net.fabricmc.loader.impl.metadata.NestedJarEntry;
import net.fabricmc.loader.impl.metadata.ParseMetadataException;

/** A downloaded jar. */
public record ModFile(String name, byte[] content, LoaderModMetadata metadata, List<ModFile> nested, Support support) {

	private static final Gson gson = new Gson();
	private static final Map<String, Support> knownMods = readKnownMods();

	/** Blocks, items, entities and everything else that is saved in the world has files in these folders. */
	private static final Pattern WORLD_CONTENT = Pattern.compile(
			"(assets/[^/]+/(blockstates|items)|data/[^/]+/(dimension|dimension_type|enchantment|loot_table|worldgen))/.+\\.json"
	);

	public static ModFile read(String name, byte[] content) throws IOException {
		Map<String, byte[]> files = unzip(content);
		byte[] json = files.get("fabric.mod.json");
		if (json == null) throw new IOException(name + " is not a Fabric mod");
		LoaderModMetadata metadata;
		try {
			metadata = ModReader.readMetadata(json, name);
		} catch (ParseMetadataException e) {
			throw new IOException(name + " has broken metadata", e);
		}
		List<ModFile> nested = new ArrayList<>();
		for (NestedJarEntry jar : metadata.getJars()) {
			byte[] file = files.get(jar.getFile());
			if (file != null) nested.add(read(jar.getFile(), file));
		}
		return new ModFile(name, content, metadata, nested, inspect(metadata, nested, files));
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

	/** This mod and the ones inside its jar. */
	Stream<ModMetadata> mods() {
		return Stream.concat(Stream.of(metadata), nested.stream().flatMap(ModFile::mods));
	}

	private static Support inspect(LoaderModMetadata metadata, List<ModFile> nested, Map<String, byte[]> files) {
		if (extendsEnums(files.get(metadata.getClassTweaker()))) return Support.RESTART;
		Stream<Support> ofNested = nested.stream().filter(mod -> !mod.isLoaded()).map(ModFile::support);
		Stream<Support> ofFiles = files.entrySet().stream().map(file -> inspect(file.getKey(), file.getValue()));
		Support known = knownMods.getOrDefault(metadata.getId(), Support.ANY_TIME);
		return Stream.concat(ofNested, ofFiles).reduce(known, BinaryOperator.maxBy(Comparator.naturalOrder()));
	}

	private static Support inspect(String path, byte[] content) {
		if (WORLD_CONTENT.matcher(path).matches()) return Support.WORLD_CLOSED;
		return path.endsWith(".class") ? MixinInspector.inspect(content) : Support.ANY_TIME;
	}

	/** Constants of a loaded enum can't be changed. */
	private static boolean extendsEnums(byte[] accessWidener) {
		return accessWidener != null && new String(accessWidener, StandardCharsets.UTF_8).contains("extend-enum");
	}

	private static Map<String, byte[]> unzip(byte[] jar) throws IOException {
		Map<String, byte[]> files = new HashMap<>();
		try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(jar))) {
			for (ZipEntry entry; (entry = zip.getNextEntry()) != null; ) files.put(entry.getName(), zip.readAllBytes());
		}
		return files;
	}

	private static Map<String, Support> readKnownMods() {
		var stream = Objects.requireNonNull(ModFile.class.getResourceAsStream("/known_mods.json"));
		return gson.fromJson(new InputStreamReader(stream, StandardCharsets.UTF_8), new TypeToken<>() {});
	}
}
