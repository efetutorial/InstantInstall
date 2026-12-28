package modinjector.mixin;

import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

import modinjector.game.Game;
import modinjector.mods.ModClasses;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import static modinjector.bytecode.ClassTools.findTarget;
import static modinjector.bytecode.Methods.withSelf;
import static modinjector.bytecode.Reflection.get;
import static modinjector.bytecode.Reflection.invoke;
import static modinjector.mixin.Injectors.annotations;
import static modinjector.mixin.Injectors.changes;
import static modinjector.mixin.Injectors.values;
import static modinjector.mixin.MixinConfigs.mixinsOf;

/** Mods use constructors as an event "the object is ready". For an object that exists already they can get it later. */
public final class ConstructorHooks {

	/** From MixinExtras, which the injector is compiled without. */
	private static final String MODIFY_VALUE = "Lcom/llamalad7/mixinextras/injector/ModifyExpressionValue;";

	/** Whether a hook of code that has run already can do its work now. */
	public static boolean canRunLate(MethodNode hook) {
		return isInject(hook) && changes(hook, "<clinit>") || waitsForObject(hook);
	}

	/** Whether the hook changes a value, {@link LateValues} look closer at it. */
	public static boolean changesValue(MethodNode hook) {
		return !isInject(hook) && Type.getReturnType(hook.desc) != Type.VOID_TYPE;
	}

	/** Whether the method waits for something that has happened already and needs nothing that is gone. */
	private static boolean waitsForObject(MethodNode hook) {
		return needsOnlyObject(hook) || waitsForResources(hook);
	}

	private static boolean isInject(MethodNode hook) {
		return annotations(hook).anyMatch(annotation -> annotation.desc.equals(Type.getDescriptor(Inject.class)));
	}

	private static boolean needsOnlyObject(MethodNode hook) {
		if (!isInject(hook) || !annotations(hook).flatMap(annotation -> values(annotation, "method").stream()).allMatch(target -> target.toString().startsWith("<init>"))) return false;
		return hook.desc.endsWith(Type.getDescriptor(CallbackInfo.class) + ")V") // local variables would be after it
				&& !usesArguments(hook);
	}

	/** Whether the method only looks at the first loading of resources, usually to do something after it. */
	private static boolean waitsForResources(MethodNode hook) {
		Type reload = Type.getType(findTarget("net/minecraft/server/packs/resources/ReloadInstance"));
		return changes(hook, "<init>") && annotations(hook).allMatch(annotation -> annotation.desc.equals(MODIFY_VALUE))
				&& hook.desc.equals(Type.getMethodDescriptor(reload, reload)) && returnsArgument(hook);
	}

	private static boolean returnsArgument(MethodNode method) {
		for (var insn : method.instructions) {
			if (insn.getOpcode() == Opcodes.ASTORE && ((VarInsnNode) insn).var == 1) return false;
			if (insn.getOpcode() == Opcodes.ARETURN && !(insn.getPrevious() instanceof VarInsnNode result && result.var == 1)) return false;
		}
		return true;
	}

	private static boolean usesArguments(MethodNode method) {
		int end = Type.getArgumentsAndReturnSizes(method.desc) >> 2; // the lowest 2 bits are the size of the result
		for (var insn : method.instructions) if (insn instanceof VarInsnNode variable && variable.var > 0 && variable.var < end) return true;
		return false;
	}

	/**
	 * Calls hooks of the mods for everything that the game has created at its start, in the render thread like the constructors.
	 * Fails if they do: the game would not start with such a mod either.
	 */
	public static void run(Collection<String> mods) throws Exception {
		List<Callable<?>> calls = new ArrayList<>();
		for (Object part : Game.parts()) collect(part, mods, calls);
		if (calls.isEmpty()) return;
		Game.runBetweenFrames(() -> {
			for (Callable<?> call : calls) call.call();
		});
	}

	private static void collect(Object object, Collection<String> mods, List<Callable<?>> calls) throws ReflectiveOperationException {
		String target = Type.getInternalName(object.getClass());
		Class<?> handlers = MixinApplier.handlersOf(target);
		if (handlers == null) return;
		for (ClassNode mixin : mixinsOf(mods, target)) {
			String mod = ModClasses.owner(mixin.name);
			for (MethodNode hook : mixin.methods) {
				if (!waitsForObject(hook)) continue;
				Object argument = waitsForResources(hook) ? finishedReload(object) : null; // the others don't use theirs
				String desc = withSelf(target, hook.desc);
				for (Method method : handlers.getMethods()) {
					if (method.getName().endsWith("$" + mod + "$" + hook.name) && Type.getMethodDescriptor(method).equals(desc)) calls.add(call(method, object, argument));
				}
			}
		}
	}

	/** The game doesn't keep the real one. Without listeners there is nothing to wait for. */
	private static Object finishedReload(Object client) throws ReflectiveOperationException {
		return invoke(findTarget("net/minecraft/server/packs/resources/SimpleReloadInstance"), "create",
				get(client, "resourceManager"), List.of(), client, client, CompletableFuture.completedFuture(null), false);
	}

	private static Callable<?> call(Method hook, Object object, Object argument) {
		Class<?>[] types = hook.getParameterTypes();
		Object[] arguments = new Object[types.length];
		arguments[0] = object;
		for (int i = 1; i < types.length; i++) {
			if (i == 1 && argument != null) arguments[i] = argument;
			else if (types[i].isPrimitive()) arguments[i] = Array.get(Array.newInstance(types[i], 1), 0);
		}
		return () -> hook.invoke(null, arguments);
	}
}
