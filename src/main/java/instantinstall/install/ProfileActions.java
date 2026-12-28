package instantinstall.install;

import java.util.concurrent.Callable;
import java.util.function.Consumer;

import instantinstall.settings.Profiles;
import modinjector.game.Game;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** What the player can do with profiles. Called by the render thread. */
public final class ProfileActions {

	private static final Logger logger = LoggerFactory.getLogger("Instant Install");
	private static final Minecraft minecraft = Minecraft.getInstance();

	private ProfileActions() {}

	/** Saves the mods that are on. */
	public static void save(String name) {
		run(() -> {
			Profiles.save(name, ModsFolder.byId(ModsFolder.jars()).keySet());
			return name;
		}, saved -> {});
	}

	public static void switchTo(String name) {
		run(() -> new ProfileSwitch(Profiles.mods(name)), profile -> {
			Component changes = profile.changes();
			if (changes.getSiblings().isEmpty()) Dialogs.show(Component.translatable("instant-install.profiles.same"), changes);
			else Dialogs.ask("switch", name, changes, () -> {
				Installer.forgetRestarts();
				run(() -> {
					profile.run();
					return profile;
				}, done -> {});
			}, () -> {});
		});
	}

	/** The player can't do anything else meanwhile. The screen is built again afterwards. */
	private static <T> void run(Callable<T> work, Consumer<T> next) {
		Screen previous = minecraft.gui.screen();
		minecraft.gui.setScreen(new GenericMessageScreen(Component.translatable("instant-install.state.working")));
		Installer.inBackground(work).whenCompleteAsync((result, error) -> {
			minecraft.gui.setScreen(previous);
			Installer.refresh(); // even if only a part has worked
			if (error == null) {
				next.accept(result);
				return;
			}
			logger.error("Failed to use a profile", error);
			Dialogs.show(Component.translatable("instant-install.profiles.failed"), Component.translatable("instant-install.profiles.failed.message"));
		}, Game::execute);
	}
}
