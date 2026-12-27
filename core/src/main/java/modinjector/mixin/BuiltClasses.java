package modinjector.mixin;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import modinjector.Natives;
import modinjector.bytecode.Redefinitions;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.CodeSizeEvaluator;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodNode;

import static modinjector.bytecode.ClassTools.readClass;
import static modinjector.bytecode.ClassTools.toByteArray;
import static modinjector.bytecode.CodeComparison.compareMethods;
import static modinjector.bytecode.Redefinitions.applyRedefinitions;
import static modinjector.bytecode.Redefinitions.collect;
import static modinjector.bytecode.Redefinitions.pending;

/**
 * Classes that were built when mods went off or came back. The JVM never unloads what is generated for them, so they are built only once.
 * When a switch is repeated, its classes get the code of both sides, and from then on it only changes {@link #side}.
 */
public final class BuiltClasses {

	/** The code can take several megabytes for each switch. A player rarely goes back and forth between more of them. */
	private static final int MAX_SWITCHES = 16;
	/** The JVM never compiles longer methods, see HugeMethodLimit in its globals.hpp. */
	private static final int MAX_COMPILED_SIZE = 8000;

	/** Which code runs in the classes with both sides. */
	public static volatile boolean side;

	/** @param restore - brings back what the injector knew about these classes */
	private record Version(Map<Class<?>, byte[]> classes, Runnable restore) {}

	/** What builds new versions of classes. */
	public interface Builder {
		void run() throws Exception;
	}

	/** Changed mixins before and after it. */
	private record Switch(Map<ClassNode, List<MethodNode>> before, Map<ClassNode, List<MethodNode>> after) {}

	/** Switch -> the classes after it. */
	private static final Map<Switch, Version> versions = new HashMap<>();
	/** The last switch if the classes of the game have the code of its both sides now, otherwise null. */
	private static Switch merged;

	/** Has to be called before anything else changes classes. */
	public static void forget() throws Throwable {
		if (merged != null) {
			collect();
			separate().forEach(Redefinitions::redefineClass);
			applyRedefinitions();
			merged = null;
		}
		versions.clear();
	}

	/**
	 * Changes the classes of the game.
	 *
	 * @param before - {@link MixinConfigs#changedMixins} before the switch
	 * @param after - the same after it
	 * @param restoreBefore - {@link #snapshot} that was made before the switch
	 */
	public static void change(Map<ClassNode, List<MethodNode>> before, Map<ClassNode, List<MethodNode>> after, Runnable restoreBefore, Builder builder) throws Throwable {
		Switch there = new Switch(before, after), back = new Switch(after, before);
		Version known = versions.get(there);
		if (back.equals(merged)) {
			Redefinitions.change(() -> side = !side);
			known.restore.run();
			merged = there;
			return;
		}

		Map<Class<?>, byte[]> old = separate();
		old.forEach(Redefinitions::redefineClass);
		if (known != null) {
			Map<Class<?>, byte[]> now = versions.get(back).classes, both = new LinkedHashMap<>();
			known.classes.forEach((clazz, bytes) -> both.put(clazz, merge(now.get(clazz), bytes)));
			boolean fits = !both.containsValue(null);
			(fits ? both : known.classes).forEach(Redefinitions::redefineClass);
			applyRedefinitions();
			known.restore.run();
			merged = fits ? there : null;
			return;
		}

		builder.run();
		Map<Class<?>, byte[]> built = pending();
		for (Class<?> clazz : built.keySet()) old.computeIfAbsent(clazz, Natives::loadedBytes);
		Version next = new Version(built, snapshot());
		applyRedefinitions();
		merged = null;
		if (versions.size() >= 2 * MAX_SWITCHES) versions.clear(); // there and back
		versions.put(there, next);
		versions.put(back, new Version(old, restoreBefore));
	}

	/** The merged classes with only the code that runs now. */
	private static Map<Class<?>, byte[]> separate() {
		return merged == null ? new LinkedHashMap<>() : new LinkedHashMap<>(versions.get(merged).classes);
	}

	/** A class where the code of next runs now, and the code of the other one when {@link #side} changes. Null if the JVM would not compile it. */
	private static byte[] merge(byte[] now, byte[] next) {
		Map<String, MethodNode> others = new HashMap<>();
		for (MethodNode method : readClass(now).methods) others.put(method.name + method.desc, method);
		ClassNode result = readClass(next);
		for (MethodNode method : result.methods) {
			MethodNode other = others.get(method.name + method.desc);
			if (method.instructions.size() == 0 || compareMethods(method, other)) continue;
			merge(method, other);
			if (size(method) > MAX_COMPILED_SIZE) return null;
		}
		return toByteArray(result, true);
	}

	private static int size(MethodNode method) {
		CodeSizeEvaluator size = new CodeSizeEvaluator(null);
		method.accept(size);
		return size.getMaxSize();
	}

	private static void merge(MethodNode method, MethodNode other) {
		LabelNode start = new LabelNode();
		InsnList check = new InsnList();
		check.add(new FieldInsnNode(Opcodes.GETSTATIC, Type.getInternalName(BuiltClasses.class), "side", "Z"));
		check.add(new JumpInsnNode(side ? Opcodes.IFEQ : Opcodes.IFNE, start));
		method.instructions.insert(check);
		method.instructions.add(start);
		method.instructions.add(other.instructions);
		method.tryCatchBlocks.addAll(other.tryCatchBlocks);
		method.localVariables = null;
		method.maxLocals = Math.max(method.maxLocals, other.maxLocals);
	}

	/** The returned action restores what a rebuild changes besides the classes. */
	public static Runnable snapshot() {
		Runnable handlers = MixinApplier.snapshot(), overrides = MethodOverrides.snapshot();
		return () -> {
			handlers.run();
			overrides.run();
		};
	}
}
