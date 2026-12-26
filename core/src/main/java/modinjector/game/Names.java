package modinjector.game;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

/** The running game has intermediary names, and the code here uses the readable ones of Mojang. The build collects those that are needed. */
public final class Names {

	private static final Properties mojang = new Properties();
	private static final Map<String, String> intermediary = new HashMap<>();

	static {
		try (InputStream file = Names.class.getResourceAsStream("names.properties")) {
			if (file != null) mojang.load(file); // tests of the native library have no game
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		mojang.forEach((name, readable) -> intermediary.put((String) readable, (String) name));
	}

	private Names() {}

	/** @param name - of a class with slashes, of a field or of a method */
	public static String toMojang(String name) {
		return mojang.getProperty(name, name);
	}

	public static String toIntermediaryClass(String name) {
		return intermediary.getOrDefault(name, name);
	}
}
