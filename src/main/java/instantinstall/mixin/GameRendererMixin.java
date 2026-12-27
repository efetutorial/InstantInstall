package instantinstall.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import instantinstall.install.CrashGuard;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;

/** Guards the parts of a frame separately: the game can't draw anymore if the frame is not finished. */
@Mixin(GameRenderer.class)
abstract class GameRendererMixin {

	@WrapMethod(method = "update")
	private void instantinstall$guardUpdate(DeltaTracker deltaTracker, boolean advanceGameTime, Operation<Void> original) {
		CrashGuard.run(() -> original.call(deltaTracker, advanceGameTime));
	}

	@WrapMethod(method = "extract")
	private void instantinstall$guardExtraction(DeltaTracker deltaTracker, boolean advanceGameTime, Operation<Void> original) {
		CrashGuard.run(() -> original.call(deltaTracker, advanceGameTime));
	}

	@WrapMethod(method = "render")
	private void instantinstall$guardRendering(DeltaTracker deltaTracker, boolean advanceGameTime, Operation<Void> original) {
		CrashGuard.run(() -> original.call(deltaTracker, advanceGameTime));
	}
}
