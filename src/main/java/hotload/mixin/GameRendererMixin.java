package hotload.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import hotload.install.CrashGuard;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;

/** Guards the parts of a frame separately: the game can't draw anymore if the frame is not finished. */
@Mixin(GameRenderer.class)
abstract class GameRendererMixin {

	@WrapMethod(method = "update")
	private void hotload$guardUpdate(DeltaTracker deltaTracker, boolean advanceGameTime, Operation<Void> original) {
		CrashGuard.run(() -> original.call(deltaTracker, advanceGameTime));
	}

	@WrapMethod(method = "extract")
	private void hotload$guardExtraction(DeltaTracker deltaTracker, boolean advanceGameTime, Operation<Void> original) {
		CrashGuard.run(() -> original.call(deltaTracker, advanceGameTime));
	}

	@WrapMethod(method = "render")
	private void hotload$guardRendering(DeltaTracker deltaTracker, boolean advanceGameTime, Operation<Void> original) {
		CrashGuard.run(() -> original.call(deltaTracker, advanceGameTime));
	}
}
