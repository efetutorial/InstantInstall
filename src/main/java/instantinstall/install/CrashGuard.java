package instantinstall.install;

import java.util.Optional;
import java.util.Set;

import instantinstall.settings.Setting;
import modinjector.bytecode.Redefinitions;
import modinjector.game.Callbacks;
import modinjector.game.Game;
import modinjector.game.ResourceReload;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.components.toasts.SystemToast.SystemToastId;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Turns off an installed mod that is about to crash the game. */
public final class CrashGuard {

	private static final Logger logger = LoggerFactory.getLogger("Instant Install");

	/** Time in milliseconds. */
	private static long lastTurnedOff;

	private CrashGuard() {}

	/**
	 * @param work - a part of the main loop of the game that can be left unfinished
	 * @return whether it is finished
	 */
	public static boolean run(Runnable work) {
		long start = System.currentTimeMillis();
		try {
			work.run();
			return true;
		} catch (RuntimeException | LinkageError | StackOverflowError | AssertionError e) {
			if (!handle(e, start)) throw e;
			return false;
		}
	}

	private static synchronized boolean handle(Throwable error, long start) {
		if (start <= lastTurnedOff) return true; // the mod was still on then
		if (ResourceReload.isRunning() || Redefinitions.isCollecting()) { // it would wait for the loading, which waits for the next frame
			logger.warn("A frame is skipped because a mod is not ready yet: {}", error.toString());
			return true;
		}
		Optional<String> culprit = Setting.TURN_OFF_CRASHING_MODS.isOn() ? NativeCore.culprit(error) : Optional.empty();
		if (culprit.isEmpty()) return false;
		logger.error("{} is turned off because of a crash", culprit.get(), error);
		turnOff(culprit.get());
		lastTurnedOff = System.currentTimeMillis();
		return true;
	}

	private static void turnOff(String mod) {
		Set<String> mods = ModSwitch.idsIn(Set.of(mod));
		NativeCore.turnOffBroken(mods);
		String name = FabricLoader.getInstance().getModContainer(mod).map(container -> container.getMetadata().getName()).orElse(mod); // it is gone if it was still loading
		Minecraft minecraft = Minecraft.getInstance();
		Game.execute(() -> {
			if (minecraft.gui.screen() != null && Callbacks.isFrom(mods, minecraft.gui.screen())) minecraft.gui.setScreen(null);
			SystemToast.add(minecraft.gui.toastManager(), SystemToastId.PERIODIC_NOTIFICATION, Component.translatable("instant-install.crash.title", name), Component.translatable("instant-install.crash.message"));
		});
	}
}
