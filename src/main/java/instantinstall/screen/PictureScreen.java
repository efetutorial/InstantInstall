package instantinstall.screen;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.layouts.HeaderAndFooterLayout;
import net.minecraft.client.gui.screens.LoadingDotsText;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.CommonColors;
import net.minecraft.util.Util;

/** A picture in full size. */
final class PictureScreen extends Screen {

	private static final int MARGIN = 8;

	private final Screen parent;
	private final String url;
	private final Pictures pictures = new Pictures(() -> {});

	PictureScreen(Screen parent, String url, String title) {
		super(Component.literal(title));
		this.parent = parent;
		this.url = url;
	}

	@Override
	protected void init() {
		HeaderAndFooterLayout layout = new HeaderAndFooterLayout(this);
		layout.addToHeader(new StringWidget(title, font).setMaxWidth(width - 2 * MARGIN));
		layout.addToFooter(Button.builder(CommonComponents.GUI_BACK, button -> onClose()).build());
		layout.arrangeElements();
		layout.visitWidgets(this::addRenderableWidget);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		super.extractRenderState(graphics, mouseX, mouseY, partialTick);
		int top = HeaderAndFooterLayout.DEFAULT_HEADER_AND_FOOTER_HEIGHT;
		int availableHeight = height - 2 * top;
		Picture picture = pictures.get(url, width - 2 * MARGIN, availableHeight);
		picture.extract(graphics, 0, top, width, availableHeight);
		if (picture.isLoaded()) return;
		Component text = picture.isLoading() ? Component.literal(LoadingDotsText.get(Util.getMillis())) : Component.translatable("instant-install.picture.failed");
		graphics.centeredText(font, text, width / 2, height / 2, CommonColors.LIGHT_GRAY);
	}

	@Override
	public void removed() {
		pictures.releaseTextures();
	}

	@Override
	public void onClose() {
		minecraft.gui.setScreen(parent);
	}
}
