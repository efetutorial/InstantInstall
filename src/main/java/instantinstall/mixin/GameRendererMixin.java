package instantinstall.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import instantinstall.install.CrashGuard;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(GameRenderer.class)
abstract class GameRendererMixin {

	@WrapMethod(method = "render")
	private void instantinstall$guardRendering(DeltaTracker deltaTracker, boolean advanceGameTime, Operation<Void> original) {
		CrashGuard.run(() -> original.call(deltaTracker, advanceGameTime));
	}
}
