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
import net.minecraft.resources.Identifier;

/** Opens the installer from the title screen and the pause menu. */
public final class OpenButton {

	private static final Identifier ICON = Identifier.fromNamespaceAndPath("instant-install", "open");
	private static final int SIZE = Button.DEFAULT_HEIGHT;
	private static final int ICON_SIZE = 16;
	private static final int GAP = 4; // the same as between the buttons of the game

	private OpenButton() {}

	/** The button is the last one in the row of icons, which stays in the middle. */
	public static void addTo(Screen screen) {
		if (!(screen instanceof TitleScreen || screen instanceof PauseScreen)) return;
		List<AbstractWidget> widgets = Screens.getWidgets(screen);
		List<AbstractWidget> small = widgets.stream().filter(widget -> widget instanceof Button && widget.getWidth() == SIZE).toList();
		if (small.isEmpty()) return; // the game is paused without a menu
		int y = small.getFirst().getY(); // other mods may have small buttons elsewhere
		List<AbstractWidget> icons = small.stream().filter(widget -> widget.getY() == y).toList();

		Component title = Component.translatable("instant-install.title");
		Button button = SpriteIconButton.builder(title, pressed -> Minecraft.getInstance().gui.setScreen(new InstallerScreen(screen)), true)
				.size(SIZE, SIZE).sprite(ICON, ICON_SIZE, ICON_SIZE).build();
		button.setTooltip(Tooltip.create(title));
		int right = icons.stream().mapToInt(AbstractWidget::getRight).max().getAsInt();
		button.setPosition(right + GAP, y);
		widgets.add(button);

		int shift = (SIZE + GAP) / 2;
		icons.forEach(icon -> icon.setX(icon.getX() - shift));
		button.setX(button.getX() - shift);
	}
}
