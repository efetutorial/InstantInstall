package instantinstall;

import instantinstall.install.Installer;
import instantinstall.install.ModMenu;
import instantinstall.install.ModsFolder;
import instantinstall.screen.OpenButton;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.event.Event;
import net.minecraft.resources.ResourceLocation;

public final class InstantInstall implements ClientModInitializer {

	/** After other mods, they may add and move buttons too. */
	private static final ResourceLocation LAST = ResourceLocation.fromNamespaceAndPath("instant-install", "last");

	@Override
	public void onInitializeClient() {
		ModsFolder.deleteCleared();
		ClientTickEvents.END_CLIENT_TICK.register(minecraft -> Installer.installWaiting());
		ScreenEvents.BEFORE_INIT.register((minecraft, screen, width, height) -> ModMenu.refresh());
		ScreenEvents.AFTER_INIT.addPhaseOrdering(Event.DEFAULT_PHASE, LAST);
		ScreenEvents.AFTER_INIT.register(LAST, (minecraft, screen, width, height) -> OpenButton.addTo(screen));
	}
}
