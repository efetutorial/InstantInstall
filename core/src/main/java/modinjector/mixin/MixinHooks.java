package modinjector.mixin;

import java.lang.annotation.Annotation;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.struct.InjectionInfo;

import static modinjector.bytecode.ClassTools.classBeforeMixins;
import static modinjector.bytecode.ClassTools.declaredMethods;
import static modinjector.bytecode.ClassTools.supertypes;
import static modinjector.bytecode.Methods.loadArguments;
import static modinjector.mixin.Injectors.annotations;
import static modinjector.mixin.Injectors.changes;

/**
 * Methods of mixins that the game calls. A mod is turned off by taking them out of its mixins. The mixins themselves
 * stay applied: the JVM can't remove their fields, methods and interfaces from classes, and objects that
 * are created meanwhile get the initial values of the fields too.
 */
final class MixinHooks {

	private record Methods(List<MethodNode> all, List<MethodNode> withoutHooks) {}

	/** Methods of mixins that were turned off at least once. */
	private static final Map<ClassNode, Methods> known = new ConcurrentHashMap<>();

	/** The mixins that have no hooks now. */
	static Set<ClassNode> off() {
		return known.keySet().stream().filter(mixin -> mixin.methods != known.get(mixin).all).collect(Collectors.toSet());
	}

	/** @return whether the mixin had hooks */
	static boolean remove(ClassNode mixin, Set<Class<?>> targets) throws ReflectiveOperationException {
		if (!known.containsKey(mixin)) known.put(mixin, new Methods(mixin.methods, withoutHooks(mixin, targets)));
		return change(mixin, known.get(mixin).withoutHooks);
	}

	/** @return whether the hooks were removed */
	static boolean restore(ClassNode mixin) {
		return known.containsKey(mixin) && change(mixin, known.get(mixin).all);
	}

	private static boolean change(ClassNode mixin, List<MethodNode> methods) {
		if (mixin.methods == methods) return false;
		mixin.methods = methods;
		return true;
	}

	/** The same list if there are no hooks. */
	private static List<MethodNode> withoutHooks(ClassNode mixin, Set<Class<?>> targets) throws ReflectiveOperationException {
		Set<String> original = new HashSet<>();
		for (Class<?> target : targets) for (MethodNode m : classBeforeMixins(target).methods) original.add(m.name + m.desc);

		List<MethodNode> rest = new ArrayList<>();
		for (MethodNode method : mixin.methods) {
			if (isInjector(method) || isOverwrite(method, original)) continue;
			rest.add(isOverride(method, targets) ? callParent(method, mixin.superName) : method);
		}
		return rest.equals(mixin.methods) ? mixin.methods : rest;
	}

	/** Injectors of static blocks stay: they have worked already and never will again. */
	private static boolean isInjector(MethodNode method) {
		return hasAny(method, InjectionInfo.getRegisteredAnnotations()) && !changes(method, "<clinit>");
	}

	private static boolean isOverwrite(MethodNode method, Set<String> original) {
		return isOrdinary(method) && original.contains(method.name + method.desc);
	}

	/** Whether the mixin overrides a method that its targets inherit. */
	static boolean isOverride(MethodNode method, Set<Class<?>> targets) {
		return isOrdinary(method) && (method.access & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE | Opcodes.ACC_ABSTRACT)) == 0
				&& targets.stream().allMatch(target -> inherits(target, method));
	}

	private static boolean inherits(Class<?> target, MethodNode method) {
		return supertypes(target, new LinkedHashSet<>()).stream().filter(parent -> parent != target && !parent.isInterface())
				.flatMap(parent -> Arrays.stream(declaredMethods(parent)))
				.filter(inherited -> !Modifier.isPrivate(inherited.getModifiers()) && !Modifier.isAbstract(inherited.getModifiers()))
				.anyMatch(inherited -> inherited.getName().equals(method.name) && Type.getMethodDescriptor(inherited).equals(method.desc));
	}

	/** Whether Mixin puts the method in the class under its own name: constructors, lambdas and marked methods are different. */
	private static boolean isOrdinary(MethodNode method) {
		return !method.name.startsWith("<") && (method.access & Opcodes.ACC_SYNTHETIC) == 0 && !hasAny(method, Set.of(Shadow.class, Unique.class));
	}

	/** The JVM can't remove an overriding method, but without its own code it changes nothing. */
	static MethodNode callParent(MethodNode method, String parent) {
		MethodNode result = new MethodNode(method.access, method.name, method.desc, method.signature, method.exceptions.toArray(String[]::new));
		result.visitVarInsn(Opcodes.ALOAD, 0);
		loadArguments(result, method.desc, 1);
		result.visitMethodInsn(Opcodes.INVOKESPECIAL, parent, method.name, method.desc, false); // Mixin finds the real parent
		result.visitInsn(Type.getReturnType(method.desc).getOpcode(Opcodes.IRETURN));
		return result;
	}

	private static boolean hasAny(MethodNode method, Set<Class<? extends Annotation>> types) {
		return annotations(method).anyMatch(annotation -> types.stream().anyMatch(type -> Type.getDescriptor(type).equals(annotation.desc)));
	}
}
