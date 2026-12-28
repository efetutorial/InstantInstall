package instantinstall.install;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

import instantinstall.inspection.ModFile;
import modinjector.Injector;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModMetadata;

/** The injector with its native library, which is loaded for the first mod. */
final class NativeCore {

	/** Ids of the mods that were installed into this game and still work, also of nested ones. The newest one is the last. */
	private static final Set<String> running = Collections.synchronizedSet(new LinkedHashSet<>());
	/** Ids of the mods that the player has turned off in this game. */
	private static final Set<String> off = ConcurrentHashMap.newKeySet();
	/** Ids of the mods that were turned off because of a crash and are still off. */
	private static final Set<String> crashed = ConcurrentHashMap.newKeySet();
	private static boolean isReady;

	private NativeCore() {}

	/** Has to be called before anything else of the injector is used. */
	static synchronized void prepare() throws IOException {
		if (isReady) return;
		loadLibrary();
		isReady = true;
	}

	/** @return false if the mods can't be loaded, the game is not changed then */
	static boolean load(List<ModFile> mods) {
		return load(mods, Set.of());
	}

	/** The same, but the last file is a new version of the replaced mods. */
	static boolean load(List<ModFile> mods, Set<String> replaced) {
		List<String> ids = mods.stream().flatMap(ModFile::mods).map(ModMetadata::getId)
				.filter(id -> replaced.contains(id) || !FabricLoader.getInstance().isModLoaded(id)).filter(id -> !running.contains(id)).toList();
		running.addAll(ids); // they may crash before the loading ends
		boolean isLoaded = Injector.load(mods.stream().map(ModFile::content).toList(), replaced);
		if (isLoaded) crashed.removeAll(replaced);
		else ids.forEach(running::remove);
		ModMenu.expectRefresh();
		return isLoaded;
	}

	/** Whether the mod was installed into this game and works. */
	static boolean isRunning(String mod) {
		return running.contains(mod);
	}

	static void turnOffBroken(Set<String> mods) {
		if (!running.removeAll(mods)) return;
		Injector.turnOffBroken(mods);
		crashed.addAll(mods);
		ModMenu.expectRefresh();
	}

	static boolean hasCrashed(String mod) {
		return crashed.contains(mod);
	}

	/** All at the same moment, because every change stops the game. Mods that are on already stay as they are. */
	static void switchMods(Set<String> leaving, Set<String> returning) {
		List<String> found = returning.stream().filter(off::contains).toList();
		if (leaving.isEmpty() && found.isEmpty()) return;
		running.addAll(found); // they may crash the game now
		Injector.switchMods(leaving, found);
		found.forEach(off::remove);
		found.forEach(crashed::remove);
		running.removeAll(leaving);
		off.addAll(leaving);
		ModMenu.expectRefresh();
	}

	/** Ids of the mods that are loaded, but do nothing. */
	static Stream<String> off() {
		return Stream.concat(off.stream(), crashed.stream());
	}

	/** The installed mod to blame for the error, maybe because of a mod inside of it. If no code of mods is near, it is the last installed one: the game worked before it. */
	static Optional<String> culprit(Throwable error) {
		List<String> mods = List.copyOf(running).stream().filter(FabricLoader.getInstance()::isModLoaded).toList(); // not every nested mod fits
		if (mods.isEmpty()) return Optional.empty();
		return Optional.of(ModSwitch.jarOf(Objects.requireNonNullElse(Injector.culprit(error, mods), mods.getLast())));
	}

	private static void loadLibrary() throws IOException {
		String system = System.getProperty("os.name").split(" ")[0].toLowerCase(Locale.ROOT); // "Windows 11", "Mac OS X"
		if (System.getenv("ANDROID_ROOT") != null) system = "android"; // Java calls it Linux, but its C library is another one
		String name = System.mapLibraryName("modinjector_core");
		String path = "/natives/" + system + "-" + System.getProperty("os.arch") + "/" + name;
		try (InputStream library = NativeCore.class.getResourceAsStream(path)) {
			if (library == null) throw new FileNotFoundException("This system is not supported, there is no " + path);
			Path file = Files.createTempDirectory("modinjector").resolve(name);
			Files.copy(library, file);
			file.getParent().toFile().deleteOnExit(); // files are deleted in the reverse order
			file.toFile().deleteOnExit();
			System.load(file.toString());
		}
	}
}
