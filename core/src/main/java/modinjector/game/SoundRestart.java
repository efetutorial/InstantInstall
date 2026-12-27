package modinjector.game;

import java.util.Collection;
import java.util.Map;

import static modinjector.bytecode.Reflection.invoke;
import static modinjector.mixin.Injectors.changes;
import static modinjector.mixin.MixinConfigs.mixinsOf;

/** Mods that change the start of the sound engine have missed it, so it starts again, as after choosing another sound device. */
public final class SoundRestart {

	/** Class -> its method that runs only when the engine starts. */
	private static final Map<String, String> START = Map.of(
			"net/minecraft/client/sounds/SoundEngine", "loadLibrary",
			"com/mojang/blaze3d/audio/Library", "init"
	);

	public static void run(Object client, Collection<String> mods) throws ReflectiveOperationException {
		boolean isNeeded = START.entrySet().stream().anyMatch(start -> mixinsOf(mods, Names.toIntermediaryClass(start.getKey())).stream()
				.flatMap(mixin -> mixin.methods.stream()).anyMatch(injector -> changes(injector, start.getValue())));
		if (isNeeded) invoke(invoke(client, "getSoundManager"), "reload");
	}
}
