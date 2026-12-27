package modinjector.mixin;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;

import modinjector.mods.ModClasses;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import static modinjector.bytecode.Methods.withSelf;
import static modinjector.mixin.Injectors.values;
import static modinjector.mixin.MixinConfigs.mixinsOf;

/** Mods use the end of a constructor as an event "the object is ready". For an object that exists already they can get it later. */
public final class ConstructorHooks {

	/** The annotation of such a hook has no other parameters in "at", like a shift. */
	private static final List<List<Object>> ENDS = List.of(List.of("value", "TAIL"), List.of("value", "RETURN"));

	/** Whether the method runs at the end of the constructor and needs nothing except the object. */
	public static boolean canRunLate(MethodNode hook) {
		if (hook.visibleAnnotations == null || hook.visibleAnnotations.size() != 1) return false;
		AnnotationNode inject = hook.visibleAnnotations.get(0);
		if (!inject.desc.equals(Type.getDescriptor(Inject.class))) return false;
		if (!values(inject, "method").stream().allMatch(target -> target.toString().startsWith("<init>"))) return false;
		if (!values(inject, "at").stream().allMatch(at -> ENDS.contains(((AnnotationNode) at).values))) return false;
		return hook.desc.endsWith(Type.getDescriptor(CallbackInfo.class) + ")V") // local variables would be after it
				&& !usesArguments(hook);
	}

	private static boolean usesArguments(MethodNode method) {
		int end = Type.getArgumentsAndReturnSizes(method.desc) >> 2; // the lowest 2 bits are the size of the result
		for (var insn : method.instructions) if (insn instanceof VarInsnNode variable && variable.var > 0 && variable.var < end) return true;
		return false;
	}

	/** Calls hooks of the mods. */
	public static void run(Object object, Collection<String> mods) throws ReflectiveOperationException {
		String target = Type.getInternalName(object.getClass());
		Class<?> handlers = MixinApplier.handlersOf(target);
		if (handlers == null) return;
		for (ClassNode mixin : mixinsOf(mods, target)) {
			String mod = ModClasses.owner(mixin.name);
			for (MethodNode hook : mixin.methods) {
				if (!canRunLate(hook)) continue;
				String desc = withSelf(target, hook.desc);
				for (Method method : handlers.getMethods()) {
					if (method.getName().endsWith("$" + mod + "$" + hook.name) && Type.getMethodDescriptor(method).equals(desc)) call(method, object);
				}
			}
		}
	}

	private static void call(Method hook, Object object) throws ReflectiveOperationException {
		Object[] arguments = new Object[hook.getParameterCount()]; // the others are not used
		arguments[0] = object;
		hook.invoke(null, arguments);
	}
}
