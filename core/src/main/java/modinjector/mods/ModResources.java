package modinjector.mods;

import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

import modinjector.Rollback;

/** Serves files of mods from memory, the injector adds it to the class path of the game. */
public final class ModResources extends URLStreamHandler {

	/** All files of mods: Mixin reads classes and the refmap from here, and mods read their own resources. */
	private static final Map<String, Resource> modResources = Rollback.map();
	/** Package directory -> jar URLs of loaded mods containing classes in that package, for ClassLoader.getResources. */
	private static final Map<String, List<URL>> packages = Rollback.map();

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

	/** Registers package directories of a mod jar so ClassLoader.getResources finds them for classpath scanners. */
	public static void addJar(Path jar, Collection<String> files) {
		String base = "jar:" + jar.toUri() + "!/";
		Set<String> seen = new HashSet<>();
		for (String name : files) {
			if (!name.endsWith(".class") || name.startsWith("META-INF/")) continue;
			for (int slash = name.lastIndexOf('/'); slash > 0; slash = name.lastIndexOf('/', slash - 1)) {
				String dir = name.substring(0, slash);
				if (!seen.add(dir)) break; // parent directories of dir were already added
				try {
					URL url = URI.create(base + dir).toURL();
					List<URL> urls = packages.computeIfAbsent(dir, k -> new CopyOnWriteArrayList<>());
					if (!urls.contains(url)) urls.add(url);
				} catch (IOException ignored) {}
			}
		}
	}

	/** Appends package jar URLs of loaded mods to ClassLoader.getResources / findResources results. */
	public static Enumeration<URL> findResources(String name, Enumeration<URL> existing) {
		if (name == null) return existing;
		String dir = name;
		while (dir.startsWith("/")) dir = dir.substring(1);
		while (dir.endsWith("/")) dir = dir.substring(0, dir.length() - 1);
		List<URL> extra = packages.get(dir);
		if (extra == null || extra.isEmpty()) return existing;
		Set<URL> all = new LinkedHashSet<>();
		while (existing.hasMoreElements()) all.add(existing.nextElement());
		all.addAll(extra);
		return Collections.enumeration(all);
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
