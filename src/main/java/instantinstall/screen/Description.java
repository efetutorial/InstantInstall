package instantinstall.screen;

import java.util.List;

import instantinstall.screen.Markdown.Block;
import instantinstall.screen.Markdown.Heading;
import instantinstall.screen.Markdown.Image;
import instantinstall.screen.Markdown.Text;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.FocusableTextWidget;
import net.minecraft.client.gui.components.FocusableTextWidget.BackgroundFill;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.layouts.LayoutElement;
import net.minecraft.client.gui.layouts.LayoutSettings;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.util.CommonColors;

/** Makes widgets of a description. */
final class Description {

	private static final int TEXT_PADDING = 2; // for the frame of the selected paragraph
	private static final int PARAGRAPH_SPACE = 4; // above it
	private static final int HEADING_SPACE = 10;
	private static final int INDENT = 10;
	private static final int MARKER_SPACE = 4; // after it

	private final Screen screen;
	private final Pictures pictures;
	private final int width;

	Description(Screen screen, Pictures pictures, int width) {
		this.screen = screen;
		this.pictures = pictures;
		this.width = width;
	}

	LayoutElement layout(List<Block> blocks) {
		LinearLayout layout = LinearLayout.vertical();
		LayoutSettings textSettings = layout.newCellSettings().paddingLeft(-TEXT_PADDING); // the letters start at the edge, not the frame
		for (Block block : blocks) {
			switch (block) {
				case Heading heading -> layout.addChild(text(heading.text(), width), textSettings.copy().paddingTop(HEADING_SPACE));
				case Text text -> layout.addChild(text(text), textSettings.copy().paddingTop(text.marker().isEmpty() ? PARAGRAPH_SPACE : 0));
				case Markdown.Pictures row -> {
					List<PictureButton> buttons = row.images().stream().map(this::picture).toList();
					layout.addChild(new PictureFlow(buttons, width), layout.newCellSettings().paddingVertical(PARAGRAPH_SPACE));
				}
			}
		}
		return layout;
	}

	/** A paragraph with links. The keyboard can select it and scroll to it. */
	private FocusableTextWidget text(Component text, int width) {
		FocusableTextWidget widget = FocusableTextWidget.builder(text, screen.getFont(), TEXT_PADDING).textWidth(width).alwaysShowBorder(false)
				.backgroundFill(BackgroundFill.NEVER).build();
		widget.setCentered(false);
		widget.setComponentClickHandler(style -> {
			if (style.getClickEvent() instanceof ClickEvent.OpenUrl(var address)) ConfirmLinkScreen.confirmLinkNow(screen, address, false);
		});
		return widget;
	}

	private LayoutElement text(Text text) {
		Font font = screen.getFont();
		int indent = text.depth() * INDENT + (text.marker().isEmpty() ? 0 : font.width(text.marker()) + MARKER_SPACE);
		LinearLayout line = LinearLayout.horizontal();
		StringWidget marker = new StringWidget(indent, font.lineHeight, Component.literal(text.marker()).withColor(CommonColors.LIGHT_GRAY), font);
		line.addChild(marker, line.newCellSettings().paddingTop(TEXT_PADDING));
		line.addChild(text(text.text(), width - indent));
		return line;
	}

	private PictureButton picture(Image image) {
		return new PictureButton(pictures.get(image.url(), width, width), image.title(), button -> open(image));
	}

	private void open(Image image) {
		if (image.link() == null) Minecraft.getInstance().gui.setScreen(new PictureScreen(screen, image.url(), image.title()));
		else Links.parse(image.link()).ifPresent(address -> ConfirmLinkScreen.confirmLinkNow(screen, address, false));
	}
}
