package hotload.install;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import hotload.inspection.ModFile;
import modinjector.Injector;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModMetadata;

/** The injector with its native library, which is loaded for the first mod. */
final class NativeCore {

	/** Ids of the mods that were installed into this game and still work, also of nested ones. The newest one is the last. */
	private static final Set<String> running = Collections.synchronizedSet(new LinkedHashSet<>());
	/** Ids of the mods that the player has turned off in this game. */
	private static final Set<String> off = ConcurrentHashMap.newKeySet();
	/** Ids of the mods whose new versions work under other names of classes, code of other mods would find the old ones. */
	private static final Set<String> updated = ConcurrentHashMap.newKeySet();
	private static boolean isReady;

	private NativeCore() {}

	/** Has to be called before anything else of the injector is used. */
	static synchronized void prepare() throws IOException {
		if (isReady) return;
		loadLibrary();
		isReady = true;
	}

	/**
	 * @param replaced - ids of loaded mods, the last file is their new version
	 * @return false if the mods can't be loaded, the game is not changed then
	 */
	static boolean load(List<ModFile> mods, Set<String> replaced) {
		List<String> ids = mods.stream().flatMap(ModFile::mods).map(ModMetadata::getId)
				.filter(id -> replaced.contains(id) || !FabricLoader.getInstance().isModLoaded(id)).filter(id -> !running.contains(id)).toList();
		running.addAll(ids); // they may crash before the loading ends
		boolean isLoaded = Injector.load(mods.stream().map(ModFile::content).toList(), replaced);
		if (isLoaded) updated.addAll(replaced);
		else ids.forEach(running::remove);
		return isLoaded;
	}

	static boolean isUpdated(String mod) {
		return updated.contains(mod);
	}

	static void turnOffBroken(Set<String> mods) {
		if (running.removeAll(mods)) Injector.turnOff(mods, true);
	}

	/** Prepared by {@link ModSwitch}. */
	static void turnOff(Set<String> mods) {
		Injector.turnOff(mods, false);
		running.removeAll(mods);
		off.addAll(mods);
	}

	/** Mods that are not off stay as they are. */
	static void turnOn(Set<String> mods) {
		List<String> found = mods.stream().filter(off::contains).toList();
		if (found.isEmpty()) return;
		running.addAll(found); // they may crash the game now
		Injector.turnOn(found);
		found.forEach(off::remove);
	}

	/** The installed mod to blame for the error, maybe because of a mod inside of it. If no code of mods is near, it is the last installed one: the game worked before it. */
	static Optional<String> culprit(Throwable error) {
		List<String> mods = List.copyOf(running);
		if (mods.isEmpty()) return Optional.empty();
		return Optional.of(ModSwitch.jarOf(Objects.requireNonNullElse(Injector.culprit(error, mods), mods.getLast())));
	}

	private static void loadLibrary() throws IOException {
		String system = System.getProperty("os.name").split(" ")[0].toLowerCase(Locale.ROOT); // "Windows 11", "Mac OS X"
		String name = System.mapLibraryName("modinjector_core");
		String path = "/natives/" + system + "-" + System.getProperty("os.arch") + "/" + name;
		try (InputStream library = NativeCore.class.getResourceAsStream(path)) {
			if (library == null) throw new FileNotFoundException("This system is not supported, there is no " + path);
			Path file = Files.createTempDirectory("modinjector").resolve(name);
			Files.copy(library, file, StandardCopyOption.REPLACE_EXISTING);
			file.getParent().toFile().deleteOnExit(); // files are deleted in the reverse order
			file.toFile().deleteOnExit();
			System.load(file.toString());
		}
	}
}
