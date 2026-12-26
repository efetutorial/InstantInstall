package hotload.install;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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

	private ModsFolder() {}

	static List<Path> jars() throws IOException {
		List<Path> result = new ArrayList<>();
		if (!Files.isDirectory(FOLDER)) return result;
		try (DirectoryStream<Path> jars = Files.newDirectoryStream(FOLDER, "*.jar")) {
			jars.forEach(result::add);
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
		}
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
			Runtime.getRuntime().addShutdownHook(new Thread(() -> clear(jar), "Hotload deletes " + jar.getFileName()));
		}
	}

	private static void clear(Path jar) {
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
