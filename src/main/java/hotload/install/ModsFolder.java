package hotload.install;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipFile;

import hotload.inspection.ModFile;
import modinjector.mods.ModReader;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.impl.metadata.ParseMetadataException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Jars that Fabric loads at startup. */
public final class ModsFolder {

	private static final Logger logger = LoggerFactory.getLogger("Hotload");
	private static final Path FOLDER = FabricLoader.getInstance().getGameDir().resolve("mods");

	/** An archive without files, it is only the "end of central directory record": its signature and zeros. */
	private static final byte[] EMPTY_JAR = Arrays.copyOf(new byte[] {'P', 'K', 5, 6}, ZipFile.ENDHDR);

	private static final String DISABLED = ".disabled"; // launchers use the same ending

	/** Jars that Windows does not let to delete before the game closes. */
	private static final Set<Path> unwanted = ConcurrentHashMap.newKeySet();

	private ModsFolder() {}

	/** Jars of mods that are on. */
	static List<Path> jars() throws IOException {
		return files("*.jar");
	}

	static List<Path> disabledJars() throws IOException {
		return files("*.jar" + DISABLED);
	}

	private static List<Path> files(String pattern) throws IOException {
		List<Path> result = new ArrayList<>();
		if (!Files.isDirectory(FOLDER)) return result;
		try (DirectoryStream<Path> files = Files.newDirectoryStream(FOLDER, pattern)) {
			files.forEach(result::add);
		}
		result.removeAll(unwanted);
		return result;
	}

	/** The jars by ids of their mods. */
	static Map<String, Path> byId(List<Path> jars) throws IOException {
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
			Path target = FOLDER.resolve(Path.of(file.name()).getFileName()); // the name comes from the network, it must not leave the folder
			Path unfinished = Files.createTempFile(FOLDER, file.id(), ".part"); // Fabric must not find half of a jar
			Files.write(unfinished, file.content());
			for (Path jar : jars()) if (!jar.equals(target) && file.id().equals(idOf(jar))) delete(jar);
			Files.move(unfinished, target, StandardCopyOption.REPLACE_EXISTING);
			unwanted.remove(target);
			for (Path jar : disabledJars()) if (file.id().equals(idOf(jar))) Files.delete(jar);
		}
	}

	/** Fabric loads only files that end with .jar. */
	static void disable(Set<String> ids) throws IOException {
		Map<String, Path> jars = byId(jars());
		jars.keySet().retainAll(ids);
		for (Path jar : jars.values()) {
			Files.copy(jar, Path.of(jar + DISABLED), StandardCopyOption.REPLACE_EXISTING);
			delete(jar);
		}
	}

	static void enable(Set<String> ids) throws IOException {
		Map<String, Path> disabled = byId(disabledJars());
		disabled.keySet().retainAll(ids);
		for (Path file : disabled.values()) {
			Path jar = enabled(file);
			if (!unwanted.remove(jar)) Files.copy(file, jar); // otherwise the jar is still there
			Files.delete(file);
		}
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

	/** Id of the mod in the jar, null if there is none. */
	static String idOf(Path jar) throws IOException {
		try (ZipFile zip = new ZipFile(jar.toFile())) {
			var metadata = zip.getEntry("fabric.mod.json");
			return metadata == null ? null : ModReader.readMetadata(zip.getInputStream(metadata).readAllBytes(), jar.toString()).getId();
		} catch (ParseMetadataException e) {
			return null;
		}
	}

	static void delete(Path jar) throws IOException {
		try {
			Files.deleteIfExists(jar);
		} catch (FileSystemException e) { // Windows does not delete files that are open, but they can be overwritten
			unwanted.add(jar);
			Runtime.getRuntime().addShutdownHook(new Thread(() -> clear(jar), "Hotload deletes " + jar.getFileName()));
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
			for (Path jar : jars()) if (Files.size(jar) == EMPTY_JAR.length) Files.deleteIfExists(jar);
		} catch (IOException e) {
			logger.error("Can't clean the mods folder", e);
		}
	}
}
