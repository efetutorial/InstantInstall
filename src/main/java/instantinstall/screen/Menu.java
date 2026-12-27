package instantinstall.screen;

import java.util.function.Consumer;
import java.util.function.Function;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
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
		return Button.builder(text, button -> Minecraft.getInstance().gui.setScreen(new Menu<>(parent, button, values, selected, label, onSelect))).width(width).build();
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
	public boolean mouseClicked(MouseButtonEvent event, boolean isDoubleClick) {
		if (!super.mouseClicked(event, isDoubleClick)) onClose();
		return true;
	}

	/** @param mouseX - not for the parent, nothing there reacts to the mouse now */
	@Override
	public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		parent.extractBackground(graphics, -1, -1, partialTick);
		graphics.nextStratum();
		parent.extractRenderState(graphics, -1, -1, partialTick);
		graphics.nextStratum();
	}

	/** The button is somewhere else in a window of another size. */
	@Override
	protected void repositionElements() {
		onClose();
	}

	@Override
	public void onClose() {
		minecraft.gui.setScreen(parent);
	}
}
