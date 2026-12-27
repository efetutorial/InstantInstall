package instantinstall.settings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListMap;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Named lists of mods. Every line of the file is "name=id,id": a broken one does not affect the others, unlike in Properties. */
public final class Profiles {

	private static final Logger logger = LoggerFactory.getLogger("Instant Install");
	private static final Path file = FabricLoader.getInstance().getConfigDir().resolve("instant-install-profiles.txt");
	private static final Map<String, Set<String>> saved = new ConcurrentSkipListMap<>(String.CASE_INSENSITIVE_ORDER);

	static {
		try {
			if (Files.exists(file)) new String(Files.readAllBytes(file), StandardCharsets.UTF_8).lines().forEach(Profiles::read);
		} catch (IOException e) {
			logger.error("Can't read profiles", e);
		}
	}

	private static void read(String line) {
		int end = line.lastIndexOf('='); // a name can have it too, an id can't
		if (end > 0) saved.put(line.substring(0, end), Set.copyOf(Arrays.asList(line.substring(end + 1).split(","))));
	}

	public static Set<String> names() {
		return saved.keySet();
	}

	/** Ids of the mods. */
	public static Set<String> mods(String name) {
		return saved.get(name);
	}

	public static void save(String name, Set<String> mods) {
		saved.put(name, mods);
		write();
	}

	public static void delete(String name) {
		saved.remove(name);
		write();
	}

	private static void write() {
		Path unfinished = file.resolveSibling(file.getFileName() + ".part"); // the game may be closed before everything is written
		try {
			Files.createDirectories(file.getParent());
			Files.write(unfinished, saved.entrySet().stream().map(profile -> profile.getKey() + "=" + String.join(",", profile.getValue())).toList());
			Files.move(unfinished, file, StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException e) {
			logger.error("Can't save profiles", e);
		}
	}
}
