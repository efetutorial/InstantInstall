package hotload.install;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import hotload.modrinth.Modrinth;
import hotload.modrinth.Project;
import hotload.modrinth.Version;

/** Mods of the mods folder that are on Modrinth: it knows files by their hashes. */
final class Library {

	/** @param update - a newer version, null if there is none */
	record Entry(Path jar, String modId, Version update) {

		boolean isOn() {
			return jar.toString().endsWith(".jar");
		}
	}

	/** By the id of the project. */
	private static volatile Map<String, Entry> entries = Map.of();

	private Library() {}

	static Set<String> projects() {
		return entries.keySet();
	}

	/** null - the mod is not in the folder. */
	static Entry get(String project) {
		return entries.get(project);
	}

	static Optional<Version> updateFor(Project project) {
		return Optional.ofNullable(get(project.id())).map(Entry::update);
	}

	static CompletableFuture<Void> refresh() {
		return CompletableFuture.supplyAsync(Library::hashes).thenCompose(jars ->
				Modrinth.versionsOf(jars.keySet()).thenCombine(Modrinth.updatesFor(jars.keySet()), (current, newest) -> {
					Map<String, Entry> result = new HashMap<>();
					current.forEach((hash, version) -> result.put(version.projectId(), entry(jars.get(hash), version, newest.get(hash))));
					return result;
				})
		).thenAccept(result -> entries = result);
	}

	private static Entry entry(Path jar, Version current, Version newest) {
		try {
			boolean isOutdated = newest != null && !newest.id().equals(current.id()) && (newest.isRelease() || !current.isRelease());
			return new Entry(jar, ModsFolder.idOf(jar), isOutdated ? newest : null);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static Map<String, Path> hashes() {
		Map<String, Path> result = new HashMap<>();
		try {
			List<Path> jars = new ArrayList<>(ModsFolder.disabledJars());
			jars.addAll(ModsFolder.jars());
			for (Path jar : jars) result.put(Downloader.sha512(Files.readAllBytes(jar)), jar);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return result;
	}
}
