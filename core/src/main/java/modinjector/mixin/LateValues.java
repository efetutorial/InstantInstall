package modinjector.mixin;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import modinjector.Rollback;
import modinjector.bytecode.Redefinitions;
import modinjector.game.Game;
import modinjector.mods.ModClasses;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.struct.InjectionInfo;

import static modinjector.bytecode.ClassTools.findTarget;
import static modinjector.bytecode.ClassTools.isInitialized;
import static modinjector.bytecode.CodeComparison.mixinOf;
import static modinjector.bytecode.Methods.toStatic;
import static modinjector.bytecode.Reflection.field;

/**
 * Mods change values that the game calculates once: in static blocks and in constructors of its parts. If it has done that already,
 * the assignment of the field is executed again, now with the code of the mod.
 */
final class LateValues {

	/** Beginning of names of the extracted assignments, the rest is the name of the field. */
	private static final String PREFIX = "initializer$value$";
	/** Mixin names injectors prefix$id$name, Fabric adds the mod id: prefix$id$mod$name. */
	private static final int UNDECORATED_PARTS = 3, DECORATED_PARTS = 4;

	/** Hooks that the game has the values of. */
	private static final Set<String> used = Rollback.set();

	/**
	 * Moves assignments that new hooks take part in to separate methods.
	 *
	 * @param before - the class without the new mixins
	 * @throws IllegalStateException if the game needs a restart to get the values
	 */
	static void extract(ClassNode before, ClassNode after, ClassNode external) throws ReflectiveOperationException {
		Map<String, MethodNode> hooks = after.methods.stream().filter(LateValues::isValueHook).collect(Collectors.toMap(method -> method.name + method.desc, method -> method));
		if (hooks.isEmpty()) return;
		Class<?> target = findTarget(after.name);
		for (MethodNode method : isInitialized(target) ? after.methods : List.<MethodNode>of()) {
			boolean isConstructor = method.name.equals("<init>");
			if (!isConstructor && !method.name.equals("<clinit>")) continue;
			List<MethodInsnNode> calls = newCalls(method, hooks);
			if (calls.isEmpty()) continue;
			List<Object> owners = isConstructor ? parts(target) : Collections.singletonList(null);
			if (owners.isEmpty()) continue; // the next objects will be made with the hooks
			extract(before, after, method, calls, owners, external);
		}
		hooks.values().forEach(hook -> used.add(key(hook)));
	}

	private static boolean isValueHook(MethodNode method) {
		if (!MixinApplier.isOurs(method) || method.name.startsWith(Initializers.INJECTED)) return false;
		ClassNode mixin = ModClasses.get(mixinOf(method).replace('.', '/'));
		if (mixin == null) return false;
		String[] parts = method.name.split("\\$", DECORATED_PARTS);
		if (parts.length < UNDECORATED_PARTS) return false;
		String name = parts[parts.length - 1];
		String undecorated = parts.length == DECORATED_PARTS ? parts[parts.length - 2] + "$" + name : null;
		return mixin.methods.stream()
				.filter(candidate -> candidate.name.equals(name) || candidate.name.equals(undecorated))
				.anyMatch(candidate -> isValueInjector(candidate) && !ConstructorHooks.canRunLate(candidate));
	}

	private static boolean isValueInjector(MethodNode method) {
		String inject = Type.getDescriptor(Inject.class);
		return Injectors.annotations(method).anyMatch(annotation -> !annotation.desc.equals(inject)
				&& InjectionInfo.getRegisteredAnnotations().stream().anyMatch(type -> Type.getDescriptor(type).equals(annotation.desc)));
	}

	private static List<MethodInsnNode> newCalls(MethodNode method, Map<String, MethodNode> hooks) {
		List<MethodInsnNode> calls = new ArrayList<>();
		for (AbstractInsnNode insn : method.instructions) {
			if (insn instanceof MethodInsnNode call && hooks.containsKey(call.name + call.desc) && !used.contains(key(hooks.get(call.name + call.desc)))) calls.add(call);
		}
		return calls;
	}

	/** Names of hooks look like "redirect$zbc000$mod$name", the second part is different each time. */
	private static String key(MethodNode hook) {
		String[] parts = hook.name.split("\\$", 3);
		return mixinOf(hook) + "$" + parts[parts.length - 1];
	}

	private static void extract(ClassNode before, ClassNode after, MethodNode method, List<MethodInsnNode> calls, List<Object> owners, ClassNode external)
			throws ReflectiveOperationException {
		List<Integer> boundaries = boundaries(before.name, method);
		for (MethodInsnNode call : calls) {
			int position = method.instructions.indexOf(call);
			int end = findEnd(method, boundaries, position);
			int start = findStart(method, boundaries, position, end);
			if (start < 0 || !(method.instructions.get(end) instanceof FieldInsnNode assignment)
					|| !canRepeat(before, after, method, start, assignment, owners)) {
				throw new IllegalStateException(call.name + " changes a value of " + before.name + " that the game uses already");
			}
			String name = PREFIX + assignment.name;
			if (external.methods.stream().noneMatch(added -> added.name.equals(name))) external.methods.add(copy(before.name, method, start, end, name));
		}
	}

	/** Index of the last instruction of the statement, following local stores between chained injectors. */
	private static int findEnd(MethodNode method, List<Integer> boundaries, int position) {
		int next = 0;
		while (next < boundaries.size() && boundaries.get(next) <= position) next++;
		int end = lastCode(method, (next < boundaries.size() ? boundaries.get(next) : method.instructions.size()) - 1);
		while (next < boundaries.size() && isStore(method.instructions.get(end))) {
			next++;
			end = lastCode(method, (next < boundaries.size() ? boundaries.get(next) : method.instructions.size()) - 1);
		}
		return end;
	}

	/** Index of the first instruction of the statement, walking back across temporary local stores like Mixin's storeArgs. */
	private static int findStart(MethodNode method, List<Integer> boundaries, int position, int end) {
		if (boundaries.isEmpty()) return -1;
		int index = boundaries.size() - 1;
		while (index > 0 && boundaries.get(index) > position) index--;
		int params = method.name.equals("<init>") ? Type.getArgumentsAndReturnSizes(method.desc) >> 2 : 0; // the lowest 2 bits are the size of the result
		int start = boundaries.get(index);
		Set<Integer> missing = missingLocals(method, start, end);
		while (!missing.isEmpty() && index > 0) {
			if (missing.stream().anyMatch(var -> var < params)) return -1;
			int prevEnd = lastCode(method, start - 1);
			if (!(method.instructions.get(prevEnd) instanceof VarInsnNode store)
					|| !isStore(store) || !missing.contains(store.var)) return -1;
			start = boundaries.get(--index);
			missing = missingLocals(method, start, end);
		}
		return missing.isEmpty() ? start : -1;
	}

	private static int lastCode(MethodNode method, int index) {
		while (index > 0 && method.instructions.get(index).getOpcode() < 0) index--;
		return index;
	}

	private static boolean isStore(AbstractInsnNode insn) {
		int opcode = insn.getOpcode();
		return opcode >= Opcodes.ISTORE && opcode <= Opcodes.ASTORE;
	}

	private static Set<Integer> missingLocals(MethodNode method, int start, int end) {
		Set<Integer> stored = new HashSet<>(), missing = new HashSet<>();
		if (method.name.equals("<init>")) stored.add(0); // this
		for (int i = start; i < end; i++) {
			AbstractInsnNode insn = method.instructions.get(i);
			if (insn instanceof IincInsnNode inc && !stored.contains(inc.var)) missing.add(inc.var);
			if (!(insn instanceof VarInsnNode variable)) continue;
			if (isStore(insn)) stored.add(variable.var);
			else if (!stored.contains(variable.var)) missing.add(variable.var);
		}
		return missing;
	}

	/** Numbers of the instructions that statements begin with: the stack is empty there. */
	private static List<Integer> boundaries(String owner, MethodNode method) {
		try {
			Frame<BasicValue>[] frames = new Analyzer<>(new BasicInterpreter()).analyzeAndComputeMaxs(owner, method);
			List<Integer> found = new ArrayList<>();
			for (int i = 0; i < frames.length; i++) if (frames[i] != null && frames[i].getStackSize() == 0) found.add(i);
			return found;
		} catch (AnalyzerException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Whether nobody else has got the old value, and the new one can be made of what is still here. */
	private static boolean canRepeat(ClassNode before, ClassNode after, MethodNode method, int start, FieldInsnNode assignment, List<Object> owners) throws ReflectiveOperationException {
		boolean isAssignment = assignment.getOpcode() == Opcodes.PUTFIELD || assignment.getOpcode() == Opcodes.PUTSTATIC;
		if (!isAssignment || !assignment.owner.equals(before.name) || !isOwnConstant(before, after, assignment.name)) return false;

		int end = method.instructions.indexOf(assignment);
		for (int i = start; i < end; i++) {
			AbstractInsnNode insn = method.instructions.get(i);
			if (insn instanceof JumpInsnNode) return false;
			if (insn instanceof FieldInsnNode write && (write.getOpcode() == Opcodes.PUTFIELD || write.getOpcode() == Opcodes.PUTSTATIC)) return false;
		}

		Class<?> target = findTarget(before.name);
		boolean isRead = false;
		for (int i = end + 1; i < method.instructions.size(); i++) {
			isRead |= method.instructions.get(i) instanceof FieldInsnNode field && field.name.equals(assignment.name) && field.owner.equals(assignment.owner);
		}
		for (Object owner : owners) {
			Object old = field(target, assignment.name).get(owner);
			if (!isContainer(old) && (isRead || !isUnchanging(old))) return false;
		}
		return true;
	}

	private static boolean isOwnConstant(ClassNode before, ClassNode after, String name) {
		if (before.fields.stream().noneMatch(field -> field.name.equals(name))) return false;
		return after.fields.stream().filter(field -> field.name.equals(name)).anyMatch(LateValues::isOwnConstant);
	}

	private static boolean isOwnConstant(FieldNode field) {
		if ((field.access & Opcodes.ACC_FINAL) == 0) return false;
		if ((field.access & Opcodes.ACC_PRIVATE) != 0) return true;
		return (field.access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED)) == 0
				&& field.invisibleAnnotations != null
				&& field.invisibleAnnotations.stream().anyMatch(annotation -> annotation.desc.endsWith("/VisibleForTesting;"));
	}

	private static boolean isContainer(Object value) {
		return value instanceof Collection || value instanceof Map;
	}

	/** Whether the object has no state that would be lost with it. */
	private static boolean isUnchanging(Object value) {
		if (value == null || value instanceof String || value instanceof Number || value instanceof Boolean || value instanceof Character) return true;
		if (value.getClass().isArray()) return false;
		for (Class<?> type = value.getClass(); type != null; type = type.getSuperclass()) {
			if (Arrays.stream(type.getDeclaredFields()).map(Field::getModifiers).anyMatch(access -> !Modifier.isStatic(access) && !Modifier.isFinal(access))) return false;
		}
		return true;
	}

	private static MethodNode copy(String owner, MethodNode method, int start, int end, String name) {
		MethodNode copy = toStatic(owner, method);
		AbstractInsnNode first = copy.instructions.get(start), last = copy.instructions.get(end);
		LabelNode label = new LabelNode();
		copy.instructions.insertBefore(first, label);
		copy.instructions.insert(last, new InsnNode(Opcodes.RETURN));
		copy.instructions.insert(new JumpInsnNode(Opcodes.GOTO, label));
		copy.name = name;
		copy.desc = method.name.equals("<init>") ? "(L" + owner + ";)V" : "()V";
		copy.localVariables = null;
		return copy;
	}

	/** The values change together with the code of the game. Reflection waits for the injector then, so everything is looked up now. */
	static void run(Class<?> target, Class<?> handlers) throws ReflectiveOperationException {
		for (Method method : handlers.getMethods()) {
			if (!method.getName().startsWith(PREFIX)) continue;
			Field field = field(target, method.getName().substring(PREFIX.length()));
			if (method.getParameterCount() == 0) Redefinitions.runAfterChange(() -> assign(field, null, method));
			else for (Object part : parts(target)) Redefinitions.runAfterChange(() -> assign(field, part, method, part));
		}
	}

	private static List<Object> parts(Class<?> type) throws ReflectiveOperationException {
		return Game.parts().stream().filter(part -> part.getClass() == type).toList();
	}

	private static void assign(Field field, Object owner, Method assignment, Object... arguments) throws ReflectiveOperationException {
		Object old = field.get(owner);
		assignment.invoke(null, arguments);
		fill(field.get(owner), old);
	}

	@SuppressWarnings("unchecked")
	private static void fill(Object container, Object old) {
		if (container instanceof Collection<?> collection && old instanceof Collection<?> values) {
			for (Object value : values) if (!collection.contains(value)) ((Collection<Object>) collection).add(value);
		}
		if (container instanceof Map<?, ?> map && old instanceof Map<?, ?> values) {
			values.forEach((key, value) -> {
				if (!map.containsKey(key)) ((Map<Object, Object>) map).put(key, value);
			});
		}
	}
}
