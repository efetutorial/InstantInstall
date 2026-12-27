package instantinstall.mixin;

import java.util.function.BooleanSupplier;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import instantinstall.install.CrashGuard;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(MinecraftServer.class)
abstract class MinecraftServerMixin {

	@WrapMethod(method = "tickServer")
	private void instantinstall$guardTick(BooleanSupplier hasTime, Operation<Void> original) {
		CrashGuard.run(() -> original.call(hasTime));
	}
}
