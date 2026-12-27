package instantinstall.install;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.google.common.io.MoreFiles;
import instantinstall.modrinth.Kind;
import instantinstall.modrinth.Modrinth;
import instantinstall.modrinth.Project;
import instantinstall.modrinth.Version;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Files that the player has. Modrinth knows its files by their hashes. */
final class Library {

	/**
	 * @param local     - what the file says about itself
	 * @param projectId - on Modrinth, null if it is not there
	 * @param update    - a newer version, null if there is none
	 */
	record Entry(Path file, Project local, String projectId, Version update) {

		String modId() {
			return local.slug();
		}

		boolean isOn() {
			return local.isMod() ? file.toString().endsWith(".jar") : Packs.isOn(local.kind(), file);
		}
	}

	private static final Logger logger = LoggerFactory.getLogger("Instant Install");

	/** All files by the keys of their local projects. */
	private static volatile Map<String, Entry> local = Map.of();
	/** Those of them that are on Modrinth, by the keys of the projects there. */
	private static volatile Map<String, Entry> onModrinth = Map.of();

	private static final AtomicInteger refreshes = new AtomicInteger();
	/** Number of the refresh that the maps are from. */
	private static int shown;

	private Library() {}

	/** null - the player does not have it. */
	static Entry get(Project project) {
		return onModrinth.getOrDefault(project.key(), local.get(project.key()));
	}

	/** @param key - see {@link Project#key} */
	static boolean has(String key) {
		return onModrinth.containsKey(key) || local.containsKey(key);
	}

	static Optional<Version> updateFor(Project project) {
		return Optional.ofNullable(get(project)).map(Entry::update);
	}

	static CompletableFuture<List<Project>> projects(Kind kind) {
		List<Entry> known = onModrinth.values().stream().filter(entry -> entry.local().kind() == kind).toList();
		List<Path> knownFiles = known.stream().map(Entry::file).toList();
		List<Project> unknown = local.values().stream().filter(entry -> !knownFiles.contains(entry.file())).map(Entry::local).filter(project -> project.kind() == kind).toList();
		return Modrinth.projects(known.stream().map(Entry::projectId).toList(), kind)
				.thenApply(projects -> Stream.concat(projects.stream(), unknown.stream()).toList());
	}

	static CompletableFuture<Void> refresh() {
		int number = refreshes.incrementAndGet();
		return CompletableFuture.supplyAsync(Library::readFolders).thenCompose(files -> findOnModrinth(files).thenAccept(found -> {
			Map<String, Entry> all = new HashMap<>();
			files.values().forEach(entry -> all.put(entry.local().key(), entry));
			show(number, all, found);
		}));
	}

	/** Refreshes can overtake each other. */
	private static synchronized void show(int refresh, Map<String, Entry> all, Map<String, Entry> found) {
		if (refresh < shown) return;
		shown = refresh;
		local = all;
		onModrinth = found;
	}

	/** @param files - by their hashes */
	private static CompletableFuture<Map<String, Entry>> findOnModrinth(Map<String, Entry> files) {
		return Modrinth.versionsOf(files.keySet()).thenCombine(updatesFor(files), (current, newest) -> {
			Map<String, Entry> result = new HashMap<>();
			current.forEach((hash, version) -> {
				Entry entry = files.get(hash);
				result.put(entry.local().kind() + ":" + version.projectId(), onModrinth(entry, version, newest.get(hash)));
			});
			return result;
		}).exceptionally(error -> {
			logger.warn("Modrinth is not available, installed files are shown without it: {}", error.toString());
			return Map.of();
		});
	}

	/** The newest versions by hashes of the files. */
	private static CompletableFuture<Map<String, Version>> updatesFor(Map<String, Entry> files) {
		Map<Kind, List<String>> hashes = files.keySet().stream().collect(Collectors.groupingBy(hash -> files.get(hash).local().kind()));
		Map<String, Version> result = new ConcurrentHashMap<>();
		return CompletableFuture.allOf(hashes.entrySet().stream()
				.map(ofKind -> Modrinth.updatesFor(ofKind.getValue(), ofKind.getKey()).thenAccept(result::putAll))
				.toArray(CompletableFuture[]::new)).thenApply(nothing -> result);
	}

	private static Entry onModrinth(Entry entry, Version current, Version newest) {
		boolean isOutdated = newest != null && !newest.id().equals(current.id()) && (newest.isRelease() || !current.isRelease());
		return new Entry(entry.file(), entry.local(), current.projectId(), isOutdated ? newest : null);
	}

	/** Everything by hashes of the files. */
	private static Map<String, Entry> readFolders() {
		try {
			Map<String, Entry> result = new HashMap<>();
			for (Path jar : ModsFolder.disabledJars()) read(Kind.MOD, jar, result);
			for (Path jar : ModsFolder.jars()) read(Kind.MOD, jar, result);
			for (Path file : Packs.files(Kind.RESOURCEPACK)) read(Kind.RESOURCEPACK, file, result);
			for (Path file : Packs.files(Kind.SHADER)) read(Kind.SHADER, file, result);
			Shaders.refresh();
			return result;
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static void read(Kind kind, Path file, Map<String, Entry> result) {
		try {
			Project project = kind == Kind.MOD ? LocalMods.describe(file) : Packs.describe(kind, file);
			result.put(Downloader.sha512(MoreFiles.asByteSource(file)), new Entry(file, project, null, null));
		} catch (IOException | RuntimeException e) { // nobody has checked files of the folder
			logger.warn("{} is not shown: {}", file, e.toString());
		}
	}
}
