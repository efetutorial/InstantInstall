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
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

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

	/** Results of {@link #find} that are not downloaded yet, by the id of the project. */
	private static final Map<String, CompletableFuture<List<Version>>> found = new ConcurrentHashMap<>();

	private Downloader() {}

	/** Starts to look for the mod and everything it requires, so that {@link #download} has less to wait for. */
	static CompletableFuture<List<Version>> find(Project project) {
		return found.computeIfAbsent(project.id(), id -> CompletableFuture.supplyAsync(() -> {
			Version version = newestOf(Modrinth.versions(project).join())
					.orElseThrow(() -> new IllegalStateException(project.title() + " has no version for this game"));
			List<Version> versions = new ArrayList<>();
			collect(version, versions, new HashSet<>(Set.of(id)));
			return versions;
		}));
	}

	/** The mod and everything it requires, without what is loaded already. */
	static List<ModFile> download(Project project) throws IOException {
		NativeCore.prepare(); // for the inspection of mods
		List<Version> versions;
		try {
			versions = find(project).join();
		} finally {
			found.remove(project.id()); // the next attempt asks again
		}
		List<CompletableFuture<ModFile>> mods = versions.stream().map(Version::file).map(Downloader::download).toList(); // all at once
		return mods.stream().map(CompletableFuture::join).filter(mod -> !mod.isLoaded()).toList();
	}

	/** Adds the version after everything it requires. */
	private static void collect(Version version, List<Version> versions, Set<String> visited) {
		List<String> required = version.dependencies().stream().filter(Dependency::isRequired).map(Dependency::projectId).toList();
		List<CompletableFuture<List<Version>>> dependencies = Modrinth.projects(required).join().stream()
				.filter(dependency -> !Installer.isLoaded(dependency) && visited.add(dependency.id()))
				.map(Modrinth::versions).toList();
		for (CompletableFuture<List<Version>> dependency : dependencies) {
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
