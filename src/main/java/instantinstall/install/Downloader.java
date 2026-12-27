package instantinstall.install;

import java.io.IOException;
import java.io.UncheckedIOException;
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
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.Stream;

import instantinstall.inspection.Compatibility.Conflict;
import instantinstall.inspection.ModFile;
import instantinstall.modrinth.Modrinth;
import instantinstall.modrinth.Project;
import instantinstall.modrinth.Version;
import instantinstall.modrinth.Version.Dependency;
import instantinstall.modrinth.Version.File;

/** Works in a background thread. */
final class Downloader {

	/** Results of {@link #find} that are not downloaded yet, by the id of the project. */
	private static final Map<String, CompletableFuture<List<Version>>> found = new ConcurrentHashMap<>();

	/** Of the last download, mods are downloaded one by one. null if there was none. */
	private static volatile Progress progress;

	private Downloader() {}

	static Optional<Progress> progress(Project project) {
		return Optional.ofNullable(progress).filter(last -> last.project().id().equals(project.id()) && last.part() < 1);
	}

	/** Starts to look for the mod and everything it requires, so that {@link #download} has less to wait for. */
	static CompletableFuture<List<Version>> find(Project project) {
		return found.computeIfAbsent(project.id(), id -> CompletableFuture.supplyAsync(() -> {
			Version version = Library.updateFor(project).or(() -> newestOf(Modrinth.versions(project).join()))
					.orElseThrow(() -> new IllegalStateException(project.title() + " has no version for this game"));
			List<Version> versions = new ArrayList<>();
			collect(version, versions, new HashSet<>(Set.of(id)));
			return versions;
		}));
	}

	/**
	 * Files of the mod and of what it needs, without what is there already. The mod itself is the last one.
	 *
	 * @param isUpdate - an older version of the mod is loaded
	 */
	static List<ModFile> download(Project project, boolean isUpdate) throws IOException {
		NativeCore.prepare(); // for the inspection of mods
		List<ModFile> files = new ArrayList<>(project.isLocal() ? List.of(LocalMods.file(project)) : downloadNewest(project));
		ModFile updated = isUpdate ? files.getLast() : null;
		for (ModFile file : List.copyOf(files)) if (file != updated && file.isLoaded() && ModSwitch.isSaved(file.id())) files.remove(file);
		Set<String> requested = new HashSet<>();
		for (List<String> ids = missing(files); requested.addAll(ids); ids = missing(files)) files.addAll(0, findMissing(project, ids));
		return files;
	}

	private static List<ModFile> downloadNewest(Project project) {
		found.computeIfPresent(project.id(), (id, search) -> search.isCompletedExceptionally() ? null : search); // ask again
		try {
			return download(project, find(project).join());
		} finally {
			found.remove(project.id()); // the next attempt asks again
		}
	}

	/** Ids of mods that the files need, but Modrinth does not mention. */
	private static List<String> missing(List<ModFile> files) throws IOException {
		return ModSwitch.afterRestart(files).stream().filter(Conflict::isMissing).map(conflict -> conflict.dependency().getModId()).distinct().toList();
	}

	/** Files that the player has dropped are the first choice. */
	private static List<ModFile> findMissing(Project needing, List<String> ids) {
		List<ModFile> dropped = LocalMods.dropped(ids);
		List<String> others = ids.stream().filter(id -> dropped.stream().noneMatch(file -> file.hasId(id))).toList();
		return Stream.concat(dropped.stream(), downloadMissing(needing, others).stream()).toList();
	}

	/** The id of a mod is usually its address on Modrinth too. */
	private static List<ModFile> downloadMissing(Project needing, List<String> ids) {
		List<Version> versions = new ArrayList<>();
		Set<String> visited = new HashSet<>();
		for (Project project : Modrinth.projects(ids).join()) {
			if (visited.add(project.id())) newestOf(Modrinth.versions(project).join()).ifPresent(newest -> collect(newest, versions, visited));
		}
		return download(needing, versions).stream().filter(file -> !file.isLoaded() || ids.stream().anyMatch(file::hasId)).toList();
	}

	private static List<ModFile> download(Project project, List<Version> versions) {
		LongAdder downloaded = new LongAdder();
		progress = new Progress(project, versions.stream().map(Version::file).mapToLong(File::size).sum(), downloaded);
		List<CompletableFuture<ModFile>> files = versions.stream().map(version -> download(version.file(), downloaded)).toList(); // all at once
		return files.stream().map(CompletableFuture::join).toList();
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

	private static CompletableFuture<ModFile> download(File file, LongAdder downloaded) {
		return Modrinth.download(file.url(), downloaded::add).thenApplyAsync(content -> {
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

	static String sha512(byte[] content) {
		try {
			return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-512").digest(content));
		} catch (NoSuchAlgorithmException e) {
			throw new AssertionError(e); // every JDK has it
		}
	}
}
