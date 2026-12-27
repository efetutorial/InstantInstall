package instantinstall.screen;

import java.util.function.Consumer;
import java.util.function.Function;

import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** All values of a setting below the button that opens it. A click anywhere else closes it. */
final class Menu<T> extends Screen {

	private static final int ITEM_HEIGHT = 16; // all categories fit into the lowest window, 240

	private final Screen parent;
	private final Button opener;
	private final T[] values;
	private final T selected;
	private final Function<T, Component> label;
	private final Consumer<T> onSelect;

	private Menu(Screen parent, Button opener, T[] values, T selected, Function<T, Component> label, Consumer<T> onSelect) {
		super(opener.getMessage());
		this.parent = parent;
		this.opener = opener;
		this.values = values;
		this.selected = selected;
		this.label = label;
		this.onSelect = onSelect;
	}

	static <T> Button button(Screen parent, int width, T[] values, T selected, Function<T, Component> label, Consumer<T> onSelect) {
		Component text = label.apply(selected).copy().append(" ▼");
		return Button.builder(text, button -> Minecraft.getInstance().setScreen(new Menu<>(parent, button, values, selected, label, onSelect))).width(width).build();
	}

	@Override
	protected void init() {
		LinearLayout items = LinearLayout.vertical();
		for (T value : values) {
			Button item = items.addChild(Button.builder(label.apply(value), button -> {
				onClose();
				onSelect.accept(value);
			}).size(opener.getWidth(), ITEM_HEIGHT).build());
			item.active = value != selected;
		}
		items.setPosition(opener.getX(), opener.getBottom());
		items.arrangeElements();
		items.visitWidgets(this::addRenderableWidget);
	}

	@Override
	public boolean mouseClicked(double x, double y, int button) {
		if (!super.mouseClicked(x, y, button)) onClose();
		return true;
	}

	/** @param mouseX - not for the parent, nothing there reacts to the mouse now */
	@Override
	public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		parent.render(graphics, -1, -1, partialTick);
		graphics.flush();
		RenderSystem.getDevice().createCommandEncoder().clearDepthTexture(minecraft.getMainRenderTarget().getDepthTexture(), 1); // so that nothing covers the menu
	}

	/** The button is somewhere else in a window of another size. */
	@Override
	protected void repositionElements() {
		onClose();
	}

	@Override
	public void onClose() {
		minecraft.setScreen(parent);
	}
}
