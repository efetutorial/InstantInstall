package modinjector.mixin;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import modinjector.Rollback;
import modinjector.mods.ModClasses;
import modinjector.mods.TypeNames;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodNode;

import static modinjector.bytecode.ClassTools.findClass;

/** Interfaces that mixins add to loaded classes. The JVM does not know about them. */
public final class AddedInterfaces {

	/** An interface of the mod (an accessor or one added with implements) -> targetClasses. Mod code sees it as Object. */
	private static final Map<String, List<String>> accessors = Rollback.map();
	/** An interface that has to stay itself -> targetClasses. Such objects need a wrapper. */
	private static final Map<String, List<String>> wrapped = Rollback.map();
	/** Non-static method name + desc of an added interface -> targetClasses that received it. */
	private static final Map<String, List<String>> methods = Rollback.map();

	static void addAccessor(String name, List<String> targets) {
		addTargets(accessors, name, targets);
		TypeNames.erase(name, "java/lang/Object");
	}

	/** Adds an interface with its parents. */
	static void add(String name, List<String> targets) throws ClassNotFoundException {
		ClassNode node = ModClasses.get(name);
		if (node == null) {
			Class<?> itf;
			try {
				itf = findClass(name);
			} catch (ClassNotFoundException | NoClassDefFoundError e) {
				System.out.println("[Injector] Skipped added interface " + name + ", there is no such class");
				return;
			}
			List<String> missing = new ArrayList<>(targets);
			for (String target : targets) {
				if (FabricLauncherBase.getLauncher().isClassLoaded(target.replace('/', '.')) && itf.isAssignableFrom(findClass(target))) {
					missing.remove(target);
				}
			}
			if (missing.isEmpty()) return;

			addTargets(wrapped, name, missing);
			for (Method method : itf.getMethods()) {
				if (!Modifier.isStatic(method.getModifiers()) && method.getDeclaringClass() != Object.class) {
					addTargets(methods, method.getName() + Type.getMethodDescriptor(method), missing);
				}
			}
			for (Class<?> parent : itf.getInterfaces()) add(Type.getInternalName(parent), missing);
			return;
		}

		// A lambda needs the real type of the interface, so such an interface can't be replaced with Object
		if (ModClasses.all().stream().anyMatch(c -> isLambdaIn(name, c))) addTargets(wrapped, name, targets);
		else addAccessor(name, targets);
		for (MethodNode method : node.methods) {
			if ((method.access & Opcodes.ACC_STATIC) == 0 && !method.name.startsWith("<")) {
				addTargets(methods, method.name + method.desc, targets);
			}
		}
		for (String parent : node.interfaces) add(parent, targets);
	}

	private static void addTargets(Map<String, List<String>> interfaces, String name, List<String> targets) {
		interfaces.computeIfAbsent(name, k -> new CopyOnWriteArrayList<>()).addAll(targets);
	}

	private static boolean isLambdaIn(String itf, ClassNode node) {
		for (MethodNode method : node.methods) {
			for (AbstractInsnNode insn : method.instructions) {
				if (insn instanceof InvokeDynamicInsnNode indy && indy.desc.endsWith(")L" + itf + ";")) return true;
			}
		}
		return false;
	}

	public static boolean isAccessor(String name) {
		return accessors.containsKey(name);
	}

	public static List<String> accessorTargets(String name) {
		return accessors.getOrDefault(name, Collections.emptyList());
	}

	public static boolean isWrapped(String name) {
		return wrapped.containsKey(name);
	}

	public static List<String> wrappedTargets(String name) {
		return wrapped.getOrDefault(name, Collections.emptyList());
	}

	public static boolean hasWrapped() {
		return !wrapped.isEmpty();
	}

	public static boolean hasAny() {
		return !accessors.isEmpty() || !wrapped.isEmpty();
	}

	/** Whether an added interface of owner or one of its supertypes declares the method. */
	public static boolean isAddedMethod(String owner, String name, String desc) {
		List<String> targets = methods.get(name + desc);
		if (targets == null) return false;
		if (targets.contains(owner)) return true;
		try {
			Class<?> clazz = findClass(owner);
			for (String target : targets) if (findClass(target).isAssignableFrom(clazz)) return true;
		} catch (ClassNotFoundException | NoClassDefFoundError ignored) {
		}
		return false;
	}

	/** An erased interface -> its targetClasses. */
	public static Map<String, List<String>> accessors() {
		return Collections.unmodifiableMap(accessors);
	}

	/** An interface that needs a wrapper -> its targetClasses. */
	public static Map<String, List<String>> wrapped() {
		return Collections.unmodifiableMap(wrapped);
	}

	/** Casts and checks of this type may get a wrapper: it is an interface that needs one, or its targetClass. */
	public static boolean isConvertible(String name) {
		return isWrapped(name) || wrapped.values().stream().anyMatch(targets -> targets.contains(name));
	}

	/** What counts as an instance of a type: the type itself and the targetClasses it was added to. */
	public static List<String> implementors(String name) {
		List<String> result = new ArrayList<>(accessorTargets(name));
		result.addAll(wrappedTargets(name));
		if (!ModClasses.isMixin(name)) result.add(name);
		return result;
	}

	/** Interfaces added to target, without accessors: those are mixins themselves. */
	public static List<String> of(String target) {
		List<String> result = accessorsOf(target);
		wrapped.forEach((name, targets) -> {
			if (!ModClasses.isMixin(name) && targets.contains(target)) result.add(name);
		});
		return result;
	}

	/** The same as {@link #of}, but only the interfaces that do not need a wrapper. */
	static List<String> accessorsOf(String target) {
		List<String> result = new ArrayList<>();
		accessors.forEach((name, targets) -> {
			if (!ModClasses.isMixin(name) && targets.contains(target)) result.add(name);
		});
		return result;
	}
}
