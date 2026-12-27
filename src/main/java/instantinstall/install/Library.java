package instantinstall.install;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import instantinstall.modrinth.Modrinth;
import instantinstall.modrinth.Project;
import instantinstall.modrinth.Version;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Mods of the mods folder. Modrinth knows its files by their hashes. */
final class Library {

	/**
	 * @param mod    - what the jar says about itself
	 * @param update - a newer version, null if there is none
	 */
	record Entry(Path jar, Project mod, Version update) {

		String modId() {
			return mod.slug();
		}

		boolean isOn() {
			return jar.toString().endsWith(".jar");
		}
	}

	private static final Logger logger = LoggerFactory.getLogger("Instant Install");

	/** All mods of the folder by the id of the local project. */
	private static volatile Map<String, Entry> local = Map.of();
	/** Those of them that are on Modrinth, by the id of the project there. */
	private static volatile Map<String, Entry> onModrinth = Map.of();

	private static final AtomicInteger refreshes = new AtomicInteger();
	/** Number of the refresh that the maps are from. */
	private static int shown;

	private Library() {}

	/** null - the mod is not in the folder. */
	static Entry get(String project) {
		return onModrinth.getOrDefault(project, local.get(project));
	}

	static Optional<Version> updateFor(Project project) {
		return Optional.ofNullable(get(project.id())).map(Entry::update);
	}

	static CompletableFuture<List<Project>> projects() {
		Map<String, Entry> known = onModrinth;
		List<Path> knownJars = known.values().stream().map(Entry::jar).toList();
		Stream<Project> unknown = local.values().stream().filter(entry -> !knownJars.contains(entry.jar())).map(Entry::mod);
		return Modrinth.projects(known.keySet()).thenApply(projects -> Stream.concat(projects.stream(), unknown).toList());
	}

	static CompletableFuture<Void> refresh() {
		int number = refreshes.incrementAndGet();
		return CompletableFuture.supplyAsync(Library::readFolder).thenCompose(jars -> findOnModrinth(jars).thenAccept(found -> {
			Map<String, Entry> all = new HashMap<>();
			jars.values().forEach(entry -> all.put(entry.mod().id(), entry));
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

	/** @param jars - by their hashes */
	private static CompletableFuture<Map<String, Entry>> findOnModrinth(Map<String, Entry> jars) {
		return Modrinth.versionsOf(jars.keySet()).thenCombine(Modrinth.updatesFor(jars.keySet()), (current, newest) -> {
			Map<String, Entry> result = new HashMap<>();
			current.forEach((hash, version) -> result.put(version.projectId(), withUpdate(jars.get(hash), version, newest.get(hash))));
			return result;
		}).exceptionally(error -> {
			logger.warn("Modrinth is not available, installed mods are shown without it: {}", error.toString());
			return Map.of();
		});
	}

	private static Entry withUpdate(Entry entry, Version current, Version newest) {
		boolean isOutdated = newest != null && !newest.id().equals(current.id()) && (newest.isRelease() || !current.isRelease());
		return new Entry(entry.jar(), entry.mod(), isOutdated ? newest : null);
	}

	/** Mods by hashes of their jars. */
	private static Map<String, Entry> readFolder() {
		try {
			List<Path> jars = new ArrayList<>(ModsFolder.disabledJars());
			jars.addAll(ModsFolder.jars());
			Map<String, Entry> result = new HashMap<>();
			for (Path jar : jars) read(jar, result);
			return result;
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static void read(Path jar, Map<String, Entry> result) {
		try {
			result.put(Downloader.sha512(Files.readAllBytes(jar)), new Entry(jar, LocalMods.describe(jar), null));
		} catch (IOException | RuntimeException e) { // nobody has checked files of the folder
			logger.warn("{} is not shown: {}", jar, e.toString());
		}
	}
}
