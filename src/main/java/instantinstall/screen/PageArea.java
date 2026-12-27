package instantinstall.screen;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.ContainerObjectSelectionList;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.layouts.Layout;
import net.minecraft.client.gui.narration.NarratableEntry;
import net.minecraft.client.gui.navigation.ScreenRectangle;

/** Scrolls a layout. This version of the game can only scroll lists, so this is a list with a single row. */
final class PageArea extends ContainerObjectSelectionList<PageArea.Content> {

	private static final int ROW_HEIGHT = 1_000_000; // higher than any page, a list can't change it later
	private static final int PADDING = 4; // above and below the rows of a list

	private final Layout layout;

	PageArea(Minecraft minecraft, int width, int height, int y, Layout layout) {
		super(minecraft, width, height, y, ROW_HEIGHT);
		this.layout = layout;
		layout.arrangeElements();
		addEntry(new Content());
	}

	/** Loaded pictures change the size of the layout. */
	void arrange() {
		layout.arrangeElements();
	}

	@Override
	public int getRowWidth() {
		return layout.getWidth();
	}

	@Override
	protected int getMaxPosition() {
		return layout.getHeight() + 2 * PADDING;
	}

	/** Scrolls to the widget that the keyboard has selected. */
	@Override
	protected void ensureVisible(Content content) {
		if (content.getFocused() == null) return;
		ScreenRectangle widget = content.getFocused().getRectangle();
		if (widget.top() < getY()) setScrollAmount(getScrollAmount() + widget.top() - getY() - PADDING);
		else if (widget.bottom() > getBottom()) setScrollAmount(getScrollAmount() + widget.bottom() - getBottom() + PADDING);
	}

	final class Content extends ContainerObjectSelectionList.Entry<Content> {

		private final List<AbstractWidget> widgets = new ArrayList<>();

		private Content() {
			layout.visitWidgets(widgets::add);
		}

		@Override
		public void render(GuiGraphics graphics, int index, int y, int x, int width, int height, int mouseX, int mouseY, boolean hovered, float partialTick) {
			layout.setPosition(x, y);
			widgets.forEach(widget -> widget.render(graphics, mouseX, mouseY, partialTick));
		}

		@Override
		public List<? extends GuiEventListener> children() {
			return widgets;
		}

		@Override
		public List<? extends NarratableEntry> narratables() {
			return widgets;
		}
	}
}
