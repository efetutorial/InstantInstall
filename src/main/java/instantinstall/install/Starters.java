package instantinstall.install;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import instantinstall.inspection.ModFile;
import modinjector.mods.ModReader;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.fabricmc.loader.impl.FabricLoaderImpl;

/** Some mods only start another one that they carry in their jar, and Fabric does not know that these two belong together. */
final class Starters {

	/** Id of the started mod -> id of the mod whose jar carries it. */
	private static final Map<String, String> starters = find();

	private Starters() {}

	/** The mod itself if Fabric has started it. */
	static String starterOf(String id) {
		return starters.getOrDefault(id, id);
	}

	static Stream<String> startedBy(String id) {
		return starters.keySet().stream().filter(mod -> starters.get(mod).equals(id));
	}

	private static Map<String, String> find() {
		Set<String> started = FabricLoader.getInstance().getAllMods().stream().filter(Starters::isFromElsewhere).map(mod -> mod.getMetadata().getId()).collect(Collectors.toSet());
		Map<String, String> result = new HashMap<>();
		if (started.isEmpty()) return result; // almost always, and reading all jars takes time
		try {
			for (Path jar : ModsFolder.jars()) {
				String starter = ModsFolder.idOf(jar);
				if (starter != null) for (String mod : carried(jar)) if (started.contains(mod)) result.put(mod, starter);
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return result;
	}

	/** Whether the mod is neither from the folder nor from a jar that Fabric has found inside of another one. */
	private static boolean isFromElsewhere(ModContainer mod) {
		if (mod.getOrigin().getKind() != ModOrigin.Kind.PATH || mod.getMetadata().getType().equals("builtin")) return false;
		Path folder = ModsFolder.FOLDER.toAbsolutePath().normalize();
		return !mod.getMetadata().getId().equals(FabricLoaderImpl.MOD_ID)
				&& mod.getOrigin().getPaths().stream().noneMatch(path -> path.toAbsolutePath().normalize().startsWith(folder));
	}

	/** Ids of the mods inside of the jar. */
	private static Set<String> carried(Path jar) throws IOException {
		Set<String> ids = new HashSet<>();
		try (ZipFile zip = new ZipFile(jar.toFile())) {
			for (ZipEntry entry : zip.stream().filter(file -> file.getName().endsWith(".jar")).toList()) {
				byte[] metadata = ModReader.readJar(zip.getInputStream(entry).readAllBytes()).get("fabric.mod.json");
				if (metadata != null) ids.add(ModFile.readMetadata(metadata, entry.getName()).getId());
			}
		}
		return ids;
	}
}
