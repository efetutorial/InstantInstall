package hotload;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import hotload.install.Installer;
import hotload.install.ModsFolder;
import hotload.screen.InstallerScreen;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;

public final class Hotload implements ClientModInitializer, ModMenuApi {

	@Override
	public void onInitializeClient() {
		ModsFolder.deleteCleared();
		ClientTickEvents.END_CLIENT_TICK.register(minecraft -> Installer.installDropped());
	}

	/** Mod Menu opens the installer like settings of any other mod. */
	@Override
	public ConfigScreenFactory<?> getModConfigScreenFactory() {
		return InstallerScreen::new;
	}
}
