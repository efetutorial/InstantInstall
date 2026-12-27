package modinjector.mixin;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import modinjector.game.Game;
import modinjector.mods.ModClasses;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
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

/** Mods use the end of a constructor as an event "the object is ready". For an object that exists already they can get it later. */
public final class ConstructorHooks {

	/** The annotation of such a hook has no other parameters in "at", like a shift. */
	private static final List<List<Object>> ENDS = List.of(List.of("value", "TAIL"), List.of("value", "RETURN"));

	/** From MixinExtras, which the injector is compiled without. */
	private static final String MODIFY_VALUE = "Lcom/llamalad7/mixinextras/injector/ModifyExpressionValue;";

	/** The render thread can be waiting for the injector itself, so it must not be waited for forever. */
	private static final int TIMEOUT_SECONDS = 10;

	/** Whether the method waits for something that has happened already and needs nothing that is gone. */
	public static boolean canRunLate(MethodNode hook) {
		return waitsForEnd(hook) || waitsForResources(hook);
	}

	/** Whether the method runs at the end of the constructor and needs nothing except the object. */
	private static boolean waitsForEnd(MethodNode hook) {
		if (hook.visibleAnnotations == null || hook.visibleAnnotations.size() != 1) return false;
		AnnotationNode inject = hook.visibleAnnotations.get(0);
		if (!inject.desc.equals(Type.getDescriptor(Inject.class))) return false;
		if (!values(inject, "method").stream().allMatch(target -> target.toString().startsWith("<init>"))) return false;
		if (!values(inject, "at").stream().allMatch(at -> ENDS.contains(((AnnotationNode) at).values))) return false;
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
		FutureTask<Void> task = new FutureTask<>(() -> {
			for (Callable<?> call : calls) call.call();
			return null;
		});
		((Executor) Game.client()).execute(task);
		try {
			task.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
		} finally {
			task.cancel(false); // too late, the mod is not loaded
		}
	}

	private static void collect(Object object, Collection<String> mods, List<Callable<?>> calls) throws ReflectiveOperationException {
		String target = Type.getInternalName(object.getClass());
		Class<?> handlers = MixinApplier.handlersOf(target);
		if (handlers == null) return;
		for (ClassNode mixin : mixinsOf(mods, target)) {
			String mod = ModClasses.owner(mixin.name);
			for (MethodNode hook : mixin.methods) {
				if (!canRunLate(hook)) continue;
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
		Object[] arguments = new Object[hook.getParameterCount()];
		arguments[0] = object;
		arguments[1] = argument;
		return () -> hook.invoke(null, arguments);
	}
}
