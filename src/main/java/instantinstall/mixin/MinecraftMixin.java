package instantinstall.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import instantinstall.install.CrashGuard;
import modinjector.game.ResourceReload;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(Minecraft.class)
abstract class MinecraftMixin {

	@WrapMethod(method = "runTick")
	private void instantinstall$guardFrame(boolean advanceGameTime, Operation<Void> original) {
		CrashGuard.run(() -> {
			ResourceReload.runTasks();
			original.call(advanceGameTime);
		});
	}
}
