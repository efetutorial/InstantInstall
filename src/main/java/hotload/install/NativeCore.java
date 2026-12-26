package hotload.install;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

import hotload.inspection.ModFile;
import modinjector.Injector;

/** The injector with its native library, which is loaded for the first mod. */
final class NativeCore {

	/** Ids of the mods that were installed into this game and still work, the newest one is the last. */
	private static final Set<String> running = Collections.synchronizedSet(new LinkedHashSet<>());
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
		List<String> ids = mods.stream().map(ModFile::id).toList();
		running.addAll(ids); // they may crash before the loading ends
		boolean isLoaded = Injector.load(mods.stream().map(ModFile::content).toList());
		if (!isLoaded) ids.forEach(running::remove);
		return isLoaded;
	}

	static void turnOff(Collection<String> mods) {
		List<String> found = mods.stream().filter(running::remove).toList();
		if (!found.isEmpty()) Injector.turnOff(found, true);
	}

	/** The mod to blame for the error. If no code of mods is near, it is the last installed one: the game worked before it. */
	static Optional<String> culprit(Throwable error) {
		List<String> mods = List.copyOf(running);
		if (mods.isEmpty()) return Optional.empty();
		return Optional.of(Objects.requireNonNullElse(Injector.culprit(error, mods), mods.getLast()));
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
