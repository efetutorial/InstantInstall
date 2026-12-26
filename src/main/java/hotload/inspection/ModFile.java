package hotload.inspection;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.loader.api.FabricLoader;

/** A downloaded jar. */
public record ModFile(String name, byte[] content, String id, Support support) {

	private static final Gson gson = new Gson();
	private static final Map<String, Support> knownMods = readKnownMods();

	/** Blocks, items, entities and everything else that is saved in the world has files in these folders. */
	private static final Pattern WORLD_CONTENT = Pattern.compile(
			"(assets/[^/]+/(blockstates|items)|data/[^/]+/(dimension|dimension_type|enchantment|loot_table|worldgen))/.+\\.json"
	);

	public static ModFile read(String name, byte[] content) throws IOException {
		Map<String, byte[]> files = unzip(content);
		byte[] metadata = files.get("fabric.mod.json");
		if (metadata == null) throw new IOException(name + " is not a Fabric mod");
		JsonObject json = gson.fromJson(new String(metadata, StandardCharsets.UTF_8), JsonObject.class);
		String id = json.get("id").getAsString();
		boolean extendsEnums = json.has("accessWidener") && extendsEnums(files.get(json.get("accessWidener").getAsString()));
		return new ModFile(name, content, id, extendsEnums ? Support.RESTART : inspect(id, files));
	}

	public boolean isLoaded() {
		return FabricLoader.getInstance().isModLoaded(id);
	}

	/** Constants of a loaded enum can't be changed. */
	private static boolean extendsEnums(byte[] accessWidener) {
		return accessWidener != null && new String(accessWidener, StandardCharsets.UTF_8).contains("extend-enum");
	}

	private static Support inspect(String id, Map<String, byte[]> files) throws IOException {
		Support result = knownMods.getOrDefault(id, Support.ANY_TIME);
		for (Map.Entry<String, byte[]> file : files.entrySet()) {
			String path = file.getKey();
			Support needed = Support.ANY_TIME;
			if (WORLD_CONTENT.matcher(path).matches()) needed = Support.WORLD_CLOSED;
			else if (path.endsWith(".class")) needed = MixinInspector.inspect(file.getValue());
			else if (path.startsWith("META-INF/jars/") && path.endsWith(".jar")) {
				ModFile nested = read(path, file.getValue());
				if (!nested.isLoaded()) needed = nested.support();
			}
			if (needed.compareTo(result) > 0) result = needed;
		}
		return result;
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
