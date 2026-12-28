package instantinstall.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import instantinstall.install.CrashGuard;
import modinjector.game.Game;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(Minecraft.class)
abstract class MinecraftMixin {

	/** If ticks fail until a mod gets its textures, frames without them are still drawn: some versions of the game load textures at the end of a frame. */
	@Unique
	private boolean instantinstall$isTickAllowed = true;

	@WrapMethod(method = "runTick")
	private void instantinstall$guardFrame(boolean advanceGameTime, Operation<Void> original) {
		instantinstall$isTickAllowed = CrashGuard.run(() -> {
			Game.runTasks();
			original.call(advanceGameTime && instantinstall$isTickAllowed);
		});
	}
}
