package modinjector.mods;

import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.Set;

import modinjector.Rollback;
import org.objectweb.asm.tree.ClassNode;

/** Bytecode of all classes of the loaded mods, including mixins. */
public final class ModClasses {

	private static final Map<String, ClassNode> classes = Rollback.map();
	private static final Set<String> mixins = Rollback.set();
	/** Class -> id of its mod. */
	private static final Map<String, String> owners = Rollback.map();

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

	/** Id of the mod that the class came from, null if it is not from a loaded mod. */
	public static String owner(String className) {
		int lambda = className.indexOf("$$Lambda"); // the JVM makes such classes and names them after the class with the lambda
		return owners.get((lambda < 0 ? className : className.substring(0, lambda)).replace('.', '/'));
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
