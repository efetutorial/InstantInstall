package instantinstall.install;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipFile;

import instantinstall.inspection.ModFile;
import instantinstall.modrinth.Kind;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.fabricmc.loader.impl.util.SystemProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Jars that Fabric loads at startup. */
public final class ModsFolder {

	private static final Logger logger = LoggerFactory.getLogger("Instant Install");
	private static final Path FOLDER = Path.of(System.getProperty(SystemProperties.MODS_FOLDER, FabricLoader.getInstance().getGameDir().resolve("mods").toString()));

	/** An archive without files, it is only the "end of central directory record": its signature and zeros. */
	private static final byte[] EMPTY_JAR = Arrays.copyOf(new byte[] {'P', 'K', 5, 6}, ZipFile.ENDHDR);

	private static final String DISABLED = ".disabled"; // launchers use the same ending

	/** Jars that Windows does not let to delete before the game closes. */
	private static final Set<Path> unwanted = ConcurrentHashMap.newKeySet();

	private ModsFolder() {}

	/** Jars of mods that are on. */
	static List<Path> jars() throws IOException {
		return files(FOLDER, "*.jar");
	}

	static List<Path> disabledJars() throws IOException {
		return files(FOLDER, "*.jar" + DISABLED);
	}

	/** Without those that are deleted when the game closes. */
	static List<Path> files(Path folder, String pattern) throws IOException {
		List<Path> result = new ArrayList<>();
		if (!Files.isDirectory(folder)) return result;
		try (DirectoryStream<Path> files = Files.newDirectoryStream(folder, pattern)) {
			files.forEach(result::add);
		}
		result.removeAll(unwanted);
		return result;
	}

	/** The jars by ids of their mods. */
	static Map<String, Path> byId(List<Path> jars) {
		Map<String, Path> result = new HashMap<>();
		for (Path jar : jars) {
			String id = idOf(jar);
			if (id != null) result.put(id, jar);
		}
		return result;
	}

	/** Replaces other versions of the same mods. */
	static void save(List<ModFile> files) throws IOException {
		Files.createDirectories(FOLDER);
		for (ModFile file : files) {
			List<Path> old = ofMod(file.id());
			Path unfinished = Files.createTempFile(FOLDER, file.id(), ".part"); // Fabric must not find half of a jar
			try {
				Files.write(unfinished, file.content());
				Files.move(unfinished, freeName(FOLDER, file.name()));
			} finally {
				Files.deleteIfExists(unfinished);
			}
			for (Path jar : old) delete(jar);
		}
	}

	/** All versions of the mod, on or off. */
	private static List<Path> ofMod(String id) throws IOException {
		List<Path> result = jars();
		result.addAll(disabledJars());
		result.removeIf(jar -> !id.equals(idOf(jar)));
		return result;
	}

	/** Something else can have a file with the same name, also one that is off, and Windows can't replace files that are in use. */
	static Path freeName(Path folder, String wanted) {
		String name = Path.of(wanted).getFileName().toString(); // it comes from the network and must not leave the folder
		Path result = folder.resolve(name);
		for (int i = 2; Files.exists(result) || Files.exists(disabled(result)); i++) result = folder.resolve(i + "-" + name);
		return result;
	}

	/** Fabric loads only files that end with .jar. */
	static void disable(Set<String> ids) throws IOException {
		for (Path jar : jars()) {
			String id = idOf(jar);
			if (id == null || !ids.contains(id)) continue;
			Path target = disabled(jar);
			Files.copy(jar, Files.exists(target) ? disabled(freeName(FOLDER, jar.toString())) : target);
			delete(jar);
		}
	}

	static void enable(Set<String> ids) throws IOException {
		Map<String, Path> disabled = byId(disabledJars());
		disabled.keySet().retainAll(ids);
		for (Path file : disabled.values()) {
			Path jar = enabled(file);
			if (unwanted.remove(jar)) Files.delete(file); // the jar is still there
			else Files.move(file, Files.exists(jar) ? freeName(FOLDER, jar.toString()) : jar);
		}
	}

	private static Path disabled(Path jar) {
		return Path.of(jar + DISABLED);
	}

	/** Where the jar is when the mod is on. */
	private static Path enabled(Path jar) {
		String name = jar.toString();
		return name.endsWith(DISABLED) ? Path.of(name.substring(0, name.length() - DISABLED.length())) : jar;
	}

	/** The injector has to be prepared for the inspection of the mod. */
	static ModFile read(Path jar) throws IOException {
		NativeCore.prepare();
		return ModFile.read(enabled(jar).getFileName().toString(), Files.readAllBytes(jar));
	}

	/** Id of the mod in the jar, null if it is not a mod or damaged. */
	static String idOf(Path jar) {
		try {
			return metadata(jar).getId();
		} catch (IOException e) {
			return null;
		}
	}

	static ModMetadata metadata(Path jar) throws IOException {
		try (ZipFile zip = new ZipFile(jar.toFile())) {
			return LocalMods.readMetadata(zip);
		}
	}

	static void remove(String id) throws IOException {
		for (Path jar : ofMod(id)) delete(jar);
	}

	static void delete(Path jar) throws IOException {
		try {
			Files.deleteIfExists(jar);
		} catch (FileSystemException e) { // Windows does not delete files that are open, but they can be overwritten
			unwanted.add(jar);
			Runtime.getRuntime().addShutdownHook(new Thread(() -> clear(jar), "Instant Install deletes " + jar.getFileName()));
		}
	}

	private static void clear(Path jar) {
		if (!unwanted.contains(jar)) return;
		try {
			Files.write(jar, EMPTY_JAR);
		} catch (IOException e) {
			logger.error("Can't delete {}", jar, e);
		}
	}

	/** Deletes what {@link #delete} could only clear. */
	public static void deleteCleared() {
		try {
			List<Path> files = jars();
			for (Kind kind : List.of(Kind.RESOURCEPACK, Kind.SHADER)) files.addAll(Packs.files(kind));
			for (Path file : files) if (Files.size(file) == EMPTY_JAR.length) Files.deleteIfExists(file);
		} catch (IOException e) {
			logger.error("Can't delete old files", e);
		}
	}
}
