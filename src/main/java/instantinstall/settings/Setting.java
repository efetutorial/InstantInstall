package instantinstall.settings;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Properties;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** What the player can turn off. Everything is on by default. */
public enum Setting {

	ASK_ABOUT_LIBRARIES,
	BACK_UP_WORLD,
	KEEP_ONE_BACKUP,
	REOPEN_WORLD,
	TURN_OFF_CRASHING_MODS;

	private static final Logger logger = LoggerFactory.getLogger("Instant Install");
	private static final Path file = FabricLoader.getInstance().getConfigDir().resolve("instant-install.properties");
	private static final Properties saved = read();

	/** The name in the file and in the translations. */
	public String id() {
		return name().toLowerCase(Locale.ROOT);
	}

	public boolean isOn() {
		return Boolean.parseBoolean(saved.getProperty(id(), "true"));
	}

	public void set(boolean on) {
		saved.setProperty(id(), Boolean.toString(on));
		try {
			Files.createDirectories(file.getParent());
			try (Writer writer = Files.newBufferedWriter(file)) {
				saved.store(writer, null);
			}
		} catch (IOException e) {
			logger.error("Can't save settings", e);
		}
	}

	private static Properties read() {
		Properties properties = new Properties();
		if (!Files.exists(file)) return properties;
		try (Reader reader = Files.newBufferedReader(file)) {
			properties.load(reader);
		} catch (IOException | IllegalArgumentException e) {
			logger.error("Can't read settings", e);
		}
		return properties;
	}
}
