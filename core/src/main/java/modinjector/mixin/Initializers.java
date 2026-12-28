package modinjector.mixin;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import modinjector.Rollback;
import modinjector.mods.ModClasses;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;

import static modinjector.bytecode.CodeComparison.compareInsn;
import static modinjector.bytecode.CodeComparison.isSameKind;
import static modinjector.bytecode.Methods.cloneMethod;
import static modinjector.bytecode.Methods.code;
import static modinjector.bytecode.Methods.toStatic;
import static modinjector.mixin.MixinConfigs.mixinTargets;

/** Code that mixins add to static blocks and constructors: the game has already executed them, so it is extracted and runs separately. */
public final class Initializers {

	/** targetClass -> static block after mixins were applied last time: its tail has already been executed. */
	private static final Map<String, MethodNode> appliedInitializers = Rollback.map();

	/** targetClass -> what mixins have added to its static block, until it runs. */
	private static final Map<String, Method> tails = Rollback.map();

	private static final Set<Integer> ZEROS = Set.of(Opcodes.ACONST_NULL, Opcodes.ICONST_0, Opcodes.LCONST_0, Opcodes.FCONST_0, Opcodes.DCONST_0);
	/** Mixin begins names of methods with @Inject like this, other hooks have other names. */
	static final String INJECTED = "handler$";
	private static final String INITIALIZER = "initializer$tail";
	private static final String FIELDS_INITIALIZER = "initializer$fields$";

	/** Returns the previous static block, null if mixins have not been applied to the class yet. */
	static MethodNode remember(String owner, MethodNode block) {
		return appliedInitializers.put(owner, cloneMethod(block));
	}

	/** The class has lost some mixins, what they have added to the static block must not hide the additions of the next ones. */
	static void remember(ClassNode node) {
		MethodNode none = new MethodNode(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
		none.visitInsn(Opcodes.RETURN);
		remember(node.name, node.methods.stream().filter(method -> method.name.equals("<clinit>")).findFirst().orElse(none));
	}

	/**
	 * The static block of a loaded class will not run again, so the part added by mixins
	 * becomes a separate method. null - nothing was added, only {@link LateValues} have changed.
	 *
	 * @param target - the class without the new mixins
	 */
	static MethodNode tail(ClassNode target, MethodNode before, MethodNode after) {
		List<AbstractInsnNode> a = before == null ? Collections.emptyList() : code(before);
		MethodNode copy = toStatic(null, after);
		List<AbstractInsnNode> b = code(copy);

		int from = 0;
		while (from < a.size() && from < b.size() && isSameInitializer(a.get(from), b.get(from))) from++;
		int to = 0;
		while (to < a.size() - from && to < b.size() - from && isSameInitializer(a.get(a.size() - 1 - to), b.get(b.size() - 1 - to))) to++;
		if (from == b.size() || before != null && a.size() == b.size()) return null;
		// the boundary has to be between assignments
		while (from > 0 && b.get(from - 1).getOpcode() != Opcodes.PUTSTATIC && isSameInitializer(b.get(from - 1), b.get(b.size() - 1 - to))) {
			from--;
			to++;
		}

		Set<String> ownFields = target.fields.stream().map(field -> field.name).collect(Collectors.toSet());
		boolean isAddition = from + to == a.size(); // otherwise statements of the game have changed too
		boolean hasNew = b.subList(from, b.size() - to).stream().anyMatch(insn -> isInjected(insn)
				|| insn.getOpcode() == Opcodes.PUTSTATIC && (isAddition || !ownFields.contains(((FieldInsnNode) insn).name)));
		if (!hasNew) return null;
		if (!isAddition) throw new IllegalStateException("The mods change several places of the static block of " + target.name);

		LabelNode start = new LabelNode();
		copy.instructions.insertBefore(b.get(from), start);
		if (to > 0) copy.instructions.insertBefore(b.get(b.size() - to), new InsnNode(Opcodes.RETURN));
		copy.instructions.insert(new JumpInsnNode(Opcodes.GOTO, start));
		copy.name = INITIALIZER;
		try {
			new Analyzer<>(new BasicInterpreter()).analyzeAndComputeMaxs("java/lang/Object", copy);
			return copy;
		} catch (AnalyzerException e) { // only a part of an expression has changed
			throw new IllegalStateException("The mods change the middle of a statement in the static block of " + target.name, e);
		}
	}

	/** Whether it calls a method with @Inject: Mixin gives them such names. */
	private static boolean isInjected(AbstractInsnNode insn) {
		return insn instanceof MethodInsnNode call && call.name.startsWith(INJECTED);
	}

	/** Names of methods that came from mixins are different each time they are applied. */
	private static boolean isSameInitializer(AbstractInsnNode a, AbstractInsnNode b) {
		if (compareInsn(a, b)) return true;
		if (!isSameKind(a, b) || !(a instanceof MethodInsnNode first) || !(b instanceof MethodInsnNode second)) return false;
		return first.name.contains("$") && second.name.contains("$") && first.desc.equals(second.desc);
	}

	/**
	 * Mixin adds initializers of new fields to constructors. For the objects that already exist the same part
	 * is moved to a separate method, see {@link AddedFields#initialize}.
	 *
	 * @param target - the class without mixins
	 */
	static void extract(ClassNode target, MethodNode constructor, ClassNode external) {
		String owner = target.name;
		Set<String> ownFields = target.fields.stream().map(field -> field.name).collect(Collectors.toSet());
		zeroAssignments(code(constructor)).stream().filter(assignment -> !ownFields.contains(((FieldInsnNode) assignment.getLast()).name))
				.forEach(assignment -> assignment.forEach(constructor.instructions::remove));

		for (String mixinName : ModClasses.mixins()) {
			ClassNode mixin = ModClasses.get(mixinName);
			if ((mixin.access & Opcodes.ACC_INTERFACE) != 0 || !mixinTargets(mixin).contains(owner)) continue;

			List<AbstractInsnNode> init = new ArrayList<>();
			for (MethodNode m : mixin.methods) if (m.name.equals("<init>")) init = code(m);
			int parentCall = 0;
			while (!(init.get(parentCall) instanceof MethodInsnNode call && call.name.equals("<init>"))) parentCall++;
			init = new ArrayList<>(init.subList(parentCall + 1, init.size() - 1)); // without super() and return
			zeroAssignments(init).forEach(init::removeAll);
			int from = init.isEmpty() ? -1 : indexOf(code(constructor), init);
			if (from < 0) continue;

			String name = FIELDS_INITIALIZER + mixinName.replace('/', '_');
			if (external.methods.stream().noneMatch(m -> m.name.equals(name))) {
				MethodNode copy = toStatic(owner, constructor);
				List<AbstractInsnNode> code = code(copy);
				LabelNode start = new LabelNode();
				copy.instructions.insertBefore(code.get(from), start);
				copy.instructions.insert(code.get(from + init.size() - 1), new InsnNode(Opcodes.RETURN));
				copy.instructions.insert(new JumpInsnNode(Opcodes.GOTO, start));
				copy.name = name;
				copy.desc = "(L" + owner + ";)V";
				copy.localVariables = null;
				external.methods.add(copy);
			}

			InsnList mark = new InsnList();
			mark.add(new VarInsnNode(Opcodes.ALOAD, 0));
			mark.add(new LdcInsnNode(name));
			mark.add(new MethodInsnNode(Opcodes.INVOKESTATIC, Type.getInternalName(AddedFields.class),
					"constructed", "(Ljava/lang/Object;Ljava/lang/String;)V", false));
			constructor.instructions.insertBefore(code(constructor).get(from), mark);
		}
	}

	/**
	 * Many mods write "= null" or "= 0" at new fields. It changes nothing, but every new object would get a record in {@link FieldStorage}
	 * for it, and the game creates thousands of objects in every frame.
	 */
	private static List<List<AbstractInsnNode>> zeroAssignments(List<AbstractInsnNode> code) {
		List<List<AbstractInsnNode>> found = new ArrayList<>();
		for (int i = 2; i < code.size(); i++) {
			boolean isZero = ZEROS.contains(code.get(i - 1).getOpcode()) && code.get(i).getOpcode() == Opcodes.PUTFIELD;
			if (isZero && code.get(i - 2) instanceof VarInsnNode load && load.getOpcode() == Opcodes.ALOAD && load.var == 0) found.add(code.subList(i - 2, i + 1));
		}
		return found.stream().map(List::copyOf).toList();
	}

	private static int indexOf(List<AbstractInsnNode> code, List<AbstractInsnNode> part) {
		for (int i = 0; i + part.size() <= code.size(); i++) {
			int n = 0;
			while (n < part.size() && isSameKind(code.get(i + n), part.get(n))) n++;
			if (n == part.size()) return i;
		}
		return -1;
	}

	/**
	 * Runs the new part of the static block and remembers initializers of new fields for the objects that already exist.
	 *
	 * @param handlers - the generated class with the extracted code
	 */
	static void collect(String owner, Class<?> handlers) throws ReflectiveOperationException {
		for (Method m : handlers.getMethods()) {
			if (m.getName().equals(INITIALIZER)) tails.put(owner, m);
			if (m.getName().startsWith(FIELDS_INITIALIZER)) AddedFields.addInitializer(owner, m);
		}
	}
	/** Runs added parts of static blocks in the order of the JVM: the classes that a block mentions are initialized before it goes on. */
	public static void runTails() throws ReflectiveOperationException {
		for (String owner : List.copyOf(tails.keySet())) runTail(owner);
	}

	private static void runTail(String owner) throws ReflectiveOperationException {
		Method tail = tails.remove(owner);
		if (tail == null) return;
		for (AbstractInsnNode insn : appliedInitializers.get(owner).instructions) {
			if (insn instanceof FieldInsnNode field) runTail(field.owner);
			if (insn instanceof MethodInsnNode call) runTail(call.owner);
		}
		tail.invoke(null);
	}

}
