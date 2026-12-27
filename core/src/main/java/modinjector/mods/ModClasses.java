package modinjector.mods;

import java.nio.file.Path;
import java.security.CodeSource;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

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
	/** File -> id of the mod. */
	private static final Map<Path, String> startupMods = new ConcurrentHashMap<>();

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
		owners.put(name, modId);
	}

	/**
	 * Classes that the mods have now get another owner, because a new version of a mod has the same id.
	 *
	 * @param reason - why the mods don't own them anymore
	 * @return the new owners
	 */
	public static Set<String> disown(Collection<String> mods, String reason) {
		Map<String, String> names = mods.stream().collect(Collectors.toMap(id -> id, id -> id + " " + reason)); // ids have no spaces
		changeOwners(names);
		return Set.copyOf(names.values());
	}

	/** Cancels {@link #disown}. */
	public static void own(Collection<String> mods, String reason) {
		changeOwners(mods.stream().collect(Collectors.toMap(id -> id + " " + reason, id -> id)));
	}

	private static void changeOwners(Map<String, String> names) {
		owners.replaceAll((name, mod) -> names.getOrDefault(mod, mod));
		startupMods.replaceAll((file, mod) -> names.getOrDefault(mod, mod));
	}

	/** Whether the owner is a result of {@link #disown}. */
	public static boolean isFormer(String owner) {
		return owner != null && owner.contains(" ");
	}

	/** Id of the mod that the class came from, null if it is not from a loaded mod. */
	public static String owner(String className) {
		int lambda = className.indexOf("$$Lambda"); // the JVM makes such classes and names them after the class with the lambda
		return owners.get((lambda < 0 ? className : className.substring(0, lambda)).replace('.', '/'));
	}

	/** The same for any class, also of a mod that was loaded at startup. */
	public static String owner(Class<?> clazz) {
		CodeSource source = clazz.getProtectionDomain().getCodeSource();
		boolean hasFile = source != null && source.getLocation() != null; // classes loaded later don't
		return hasFile ? startupMods.get(UrlUtil.asPath(source.getLocation())) : owner(clazz.getName());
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

	/** Without mixins of versions that were replaced. */
	public static Set<String> mixins() {
		return mixins.stream().filter(name -> !isFormer(owner(name))).collect(Collectors.toSet());
	}
}
