package hotload;

import java.util.ArrayList;
import java.util.List;

import com.terraformersmc.modmenu.gui.ModsScreen;
import hotload.install.Installer;
import hotload.install.ModsFolder;
import hotload.screen.InstallerScreen;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Adds the button that opens {@link InstallerScreen} to the bottom row of Mod Menu. */
public final class Hotload implements ClientModInitializer {

	private static final int FOOTER_HEIGHT = 36; // of Mod Menu
	private static final int BUTTON_WIDTH = 100; // three of them fit into the narrowest window, 320
	private static final int BUTTON_SPACING = 8;

	@Override
	public void onInitializeClient() {
		ModsFolder.deleteCleared();
		ClientTickEvents.END_CLIENT_TICK.register(minecraft -> Installer.installDropped());
		ScreenEvents.AFTER_INIT.register((minecraft, screen, width, height) -> {
			if (screen instanceof ModsScreen) addButton(screen);
		});
	}

	private static void addButton(Screen screen) {
		List<AbstractWidget> widgets = Screens.getWidgets(screen);
		List<AbstractWidget> footer = new ArrayList<>(widgets.stream().filter(widget -> widget.getY() > screen.height - FOOTER_HEIGHT).toList());
		if (footer.isEmpty()) return;
		int y = footer.getFirst().getY();
		Button button = Button.builder(
				Component.translatable("hotload.title"), pressed -> Screens.getMinecraft(screen).gui.setScreen(new InstallerScreen(screen))
		).build();
		widgets.add(button);
		footer.add(1, button);

		LinearLayout row = LinearLayout.horizontal().spacing(BUTTON_SPACING);
		for (AbstractWidget widget : footer) {
			widget.setWidth(BUTTON_WIDTH);
			row.addChild(widget);
		}
		row.arrangeElements();
		row.setPosition((screen.width - row.getWidth()) / 2, y);
	}
}
