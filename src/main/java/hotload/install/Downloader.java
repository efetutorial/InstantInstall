package hotload.install;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import hotload.inspection.ModFile;
import hotload.modrinth.Modrinth;
import hotload.modrinth.Project;
import hotload.modrinth.Version;
import hotload.modrinth.Version.Dependency;
import hotload.modrinth.Version.File;
import net.fabricmc.loader.api.FabricLoader;

/** Works in a background thread. */
final class Downloader {

	private static final Path MODS_FOLDER = FabricLoader.getInstance().getGameDir().resolve("mods");

	private Downloader() {}

	/** The mod and everything it requires, without what is loaded already. */
	static List<ModFile> download(Project project) throws IOException {
		Version version = newestVersion(project).orElseThrow(() -> new IOException(project.title() + " has no version for this game"));
		List<ModFile> files = new ArrayList<>();
		download(version, files, new HashSet<>(Set.of(project.id())));
		return files;
	}

	private static void download(Version version, List<ModFile> files, Set<String> visited) throws IOException {
		List<String> required = version.dependencies().stream().filter(Dependency::isRequired).map(Dependency::projectId).toList();
		for (Project dependency : Modrinth.projects(required).join()) {
			if (Installer.isLoaded(dependency) || !visited.add(dependency.id())) continue;
			Optional<Version> found = newestVersion(dependency); // jars for several loaders also list what only the others need
			if (found.isPresent()) download(found.get(), files, visited);
		}

		File file = version.file();
		byte[] content = Modrinth.download(file.url()).join();
		if (!sha512(content).equals(file.hashes().get("sha512"))) throw new IOException(file.filename() + " is damaged");
		ModFile mod = ModFile.read(file.filename(), content);
		if (!mod.isLoaded()) files.add(mod);
	}

	private static Optional<Version> newestVersion(Project project) {
		List<Version> versions = Modrinth.versions(project).join();
		return versions.stream().filter(Version::isRelease).findFirst().or(() -> versions.stream().findFirst());
	}

	static void save(List<ModFile> files) throws IOException {
		Files.createDirectories(MODS_FOLDER);
		for (ModFile file : files) {
			Path target = MODS_FOLDER.resolve(Path.of(file.name()).getFileName()); // the name comes from the network, it must not leave the folder
			Path unfinished = Files.createTempFile(MODS_FOLDER, file.id(), ".part"); // Fabric must not find half of a jar
			Files.write(unfinished, file.content());
			Files.move(unfinished, target, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	private static String sha512(byte[] content) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-512").digest(content));
		} catch (NoSuchAlgorithmException e) {
			throw new AssertionError(e); // every JDK has it
		}
	}
}
