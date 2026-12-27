package instantinstall.screen;

import java.util.List;

import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.SpriteIconButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/** Opens the installer from the title screen and the pause menu. */
public final class OpenButton {

	private static final ResourceLocation ICON = ResourceLocation.fromNamespaceAndPath("instant-install", "open");
	private static final int ICON_SIZE = 16;
	private static final int GAP = 4; // the same as between the buttons of the game

	private OpenButton() {}

	/** The button is on the right of the first one, after buttons that other mods have put there. */
	public static void addTo(Screen screen) {
		if (!(screen instanceof TitleScreen || screen instanceof PauseScreen)) return;
		List<AbstractWidget> widgets = Screens.getButtons(screen);
		widgets.stream().filter(Button.class::isInstance).findFirst().ifPresent(first -> {
			Component title = Component.translatable("instant-install.title");
			Button button = SpriteIconButton.builder(title, pressed -> Minecraft.getInstance().setScreen(new InstallerScreen(screen)), true)
					.size(Button.DEFAULT_HEIGHT, Button.DEFAULT_HEIGHT).sprite(ICON, ICON_SIZE, ICON_SIZE).build();
			button.setTooltip(Tooltip.create(title));
			button.setPosition(first.getRight() + GAP, first.getY());
			while (widgets.stream().anyMatch(widget -> widget.getRectangle().overlaps(button.getRectangle()))) button.setX(button.getRight() + GAP);
			widgets.add(button);
		});
	}
}
