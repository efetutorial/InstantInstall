package modinjector.mods;

import java.nio.file.Path;
import java.security.CodeSource;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import modinjector.Rollback;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.ModContainerImpl;
import net.fabricmc.loader.impl.util.UrlUtil;
import org.objectweb.asm.tree.ClassNode;

/** Bytecode of all classes of the loaded mods, including mixins. */
public final class ModClasses {

	private static final Map<String, ClassNode> classes = Rollback.map();
	private static final Set<String> mixins = Rollback.set();
	/** Class -> id of its mod, also of mods that failed to load: they may have added listeners. */
	private static final Map<String, String> owners = new ConcurrentHashMap<>();
	/** Owner of classes of a version that does not work: of an old one, or of a new one that is not ready. */
	public static final String INACTIVE = "(inactive)";
	/** Id of an updated mod -> {@link ClassRenamer#folderOf the folder} of its classes that work. */
	private static final Map<String, String> activeFolders = new ConcurrentHashMap<>();
	/** File -> id of the mod. */
	private static final Map<Path, String> startupMods = new HashMap<>();

	static {
		for (ModContainerImpl mod : FabricLoaderImpl.INSTANCE.getModsInternal()) {
			for (Path file : mod.getCodeSourcePaths()) startupMods.put(file, mod.getMetadata().getId());
		}
	}

	public static void add(ClassNode node) {
		classes.put(node.name, node);
	}

	public static void addMixin(ClassNode node) {
		add(node);
		mixins.add(node.name);
	}

	static void setOwner(String name, String modId) {
		boolean isTaken = modId.equals(owners.put(name, modId));
		if (isTaken) throw new IllegalStateException(modId + " has failed to load before, the JVM would use its old classes until a restart");
	}

	/** Whether the class came from a mod that has failed to load. Only the JVM still knows it. */
	public static boolean isLeftover(String name) {
		return owners.containsKey(name) && !contains(name);
	}

	/** Id of the mod that the class came from, null if it is not from a loaded mod. */
	public static String owner(String className) {
		int lambda = className.indexOf("$$Lambda"); // the JVM makes such classes and names them after the class with the lambda
		String name = (lambda < 0 ? className : className.substring(0, lambda)).replace('.', '/');
		return activeOwner(owners.get(name), ClassRenamer.folderOf(name));
	}

	private static String activeOwner(String mod, String folder) {
		return mod == null || folder.equals(activeFolders.getOrDefault(mod, "")) ? mod : INACTIVE;
	}

	/** From now on the new versions of the mods work and not the old ones. New mods inside of them are in the same folder. */
	public static void activate(Set<String> mods, String folder) {
		for (String mod : mods) activeFolders.put(mod, folder);
		owners.forEach((name, mod) -> {
			if (ClassRenamer.folderOf(name).equals(folder)) activeFolders.put(mod, folder);
		});
	}

	/** Whether classes of the mod have other names than in its jar. */
	public static boolean isRenamed(String mod) {
		return activeFolders.containsKey(mod);
	}

	/** The same for any class, also of a mod that was loaded at startup. */
	public static String owner(Class<?> clazz) {
		CodeSource source = clazz.getProtectionDomain().getCodeSource();
		boolean hasFile = source != null && source.getLocation() != null; // classes loaded later don't
		return hasFile ? activeOwner(startupMods.get(UrlUtil.asPath(source.getLocation())), "") : owner(clazz.getName());
	}

	/** null - not a class of a mod. */
	public static ClassNode get(String name) {
		return classes.get(name);
	}

	public static boolean contains(String name) {
		return classes.containsKey(name);
	}

	public static Collection<ClassNode> all() {
		return Collections.unmodifiableCollection(classes.values());
	}

	public static boolean isMixin(String name) {
		return mixins.contains(name);
	}

	public static Set<String> mixins() {
		return Collections.unmodifiableSet(mixins);
	}
}
