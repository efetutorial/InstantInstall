package modinjector.mods;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import modinjector.Rollback;

/** Serves files of mods from memory, the injector adds it to the class path of the game. */
public final class ModResources extends URLStreamHandler {

	/** All files of mods: Mixin reads classes and the refmap from here, and mods read their own resources. */
	private static final Map<String, Resource> modResources = Rollback.map();

	private record Resource(String modId, byte[] content) {

		Resource join(Resource other) {
			String lines = new String(content, StandardCharsets.UTF_8) + "\n" + new String(other.content, StandardCharsets.UTF_8);
			return new Resource(modId, lines.getBytes(StandardCharsets.UTF_8));
		}
	}

	/** Files of the mod that was loaded first win, except its own old versions. Services of all mods work together. */
	public static void add(String modId, String name, byte[] content) {
		boolean isService = name.startsWith("META-INF/services/");
		modResources.merge(name, new Resource(modId, content), (old, added) -> isService ? old.join(added) : old.modId.equals(modId) ? added : old);
	}

	@Override
	protected URLConnection openConnection(URL url) throws FileNotFoundException {
		String path = url.getPath();
		Resource resource = modResources.get(path.startsWith("/") ? path.substring(1) : path);
		if (resource == null) throw new FileNotFoundException(path);
		return new MemoryConnection(url, resource.content);
	}

	private static final class MemoryConnection extends URLConnection {

		private final byte[] data;

		MemoryConnection(URL url, byte[] data) {
			super(url);
			this.data = data;
		}

		@Override
		public void connect() {
			// the data is already in memory
		}

		@Override
		public InputStream getInputStream() {
			return new ByteArrayInputStream(data);
		}
	}
}
