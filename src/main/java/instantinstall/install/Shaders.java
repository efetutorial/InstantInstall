package instantinstall.install;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Map;
import java.util.Properties;

import net.fabricmc.loader.api.FabricLoader;

/** The shader that Iris uses. Its settings can be changed before it is installed too. */
final class Shaders {

	private static final Path SETTINGS = FabricLoader.getInstance().getConfigDir().resolve("iris.properties");
	private static final String PACK = "shaderPack";
	private static final String ENABLED = "enableShaders";

	private static volatile Properties settings = new Properties();

	private Shaders() {}

	static boolean isOn(String pack) {
		return pack.equals(settings.getProperty(PACK)) && Boolean.parseBoolean(settings.getProperty(ENABLED, "true"));
	}

	/** The player can also choose shaders on the screen of Iris. */
	static void refresh() throws IOException {
		settings = read();
	}

	private static Properties read() throws IOException {
		Properties current = new Properties();
		if (Files.exists(SETTINGS)) {
			try (InputStream file = Files.newInputStream(SETTINGS)) {
				current.load(file);
			}
		}
		return current;
	}

	static void turnOn(String pack) throws IOException {
		change(Map.of(PACK, pack, ENABLED, "true"));
		apply();
	}

	static void turnOff() throws IOException {
		change(Map.of(ENABLED, "false"));
		apply();
	}

	private static void change(Map<String, String> changes) throws IOException {
		Properties changed = read();
		changed.putAll(changes);
		Files.createDirectories(SETTINGS.getParent());
		Path unfinished = Path.of(SETTINGS + ".part"); // others must not read half of the settings
		try (OutputStream file = Files.newOutputStream(unfinished)) {
			changed.store(file, null);
		}
		Files.move(unfinished, SETTINGS, StandardCopyOption.REPLACE_EXISTING);
		settings = changed;
	}

	/** The API of Iris can't do it: it saves its own settings first. */
	private static void apply() throws IOException {
		if (!FabricLoader.getInstance().isModLoaded("iris")) return;
		try {
			Class.forName("net.irisshaders.iris.Iris").getMethod("reload").invoke(null);
		} catch (ReflectiveOperationException e) {
			throw new IOException("Iris can't load its settings again", e);
		}
	}
}
