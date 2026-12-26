package hotload.install;

import java.io.IOException;
import java.io.UncheckedIOException;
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
import java.util.concurrent.CompletableFuture;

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
		Version version = newestOf(Modrinth.versions(project).join()).orElseThrow(() -> new IOException(project.title() + " has no version for this game"));
		List<Version> versions = new ArrayList<>();
		collect(version, versions, new HashSet<>(Set.of(project.id())));

		List<CompletableFuture<ModFile>> mods = versions.stream().map(Version::file).map(Downloader::download).toList(); // all at once
		return mods.stream().map(CompletableFuture::join).filter(mod -> !mod.isLoaded()).toList();
	}

	/** Adds the version after everything it requires. */
	private static void collect(Version version, List<Version> versions, Set<String> visited) {
		List<String> required = version.dependencies().stream().filter(Dependency::isRequired).map(Dependency::projectId).toList();
		List<CompletableFuture<List<Version>>> found = Modrinth.projects(required).join().stream()
				.filter(dependency -> !Installer.isLoaded(dependency) && visited.add(dependency.id()))
				.map(Modrinth::versions).toList();
		for (CompletableFuture<List<Version>> dependency : found) {
			// jars for several loaders also list what only the others need
			newestOf(dependency.join()).ifPresent(newest -> collect(newest, versions, visited));
		}
		versions.add(version);
	}

	private static CompletableFuture<ModFile> download(File file) {
		return Modrinth.download(file.url()).thenApplyAsync(content -> {
			if (!sha512(content).equals(file.hashes().get("sha512"))) throw new IllegalStateException(file.filename() + " is damaged");
			try {
				return ModFile.read(file.filename(), content);
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});
	}

	private static Optional<Version> newestOf(List<Version> versions) {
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
