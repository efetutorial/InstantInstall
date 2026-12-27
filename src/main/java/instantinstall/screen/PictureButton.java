package instantinstall.screen;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.network.chat.Component;
import net.minecraft.util.CommonColors;

/** A picture that leads to something. It has no size until it is loaded. */
final class PictureButton extends Button {

	private final Picture picture;

	PictureButton(Picture picture, String title, OnPress onPress) {
		super(0, 0, 0, 0, Component.literal(title), onPress, DEFAULT_NARRATION);
		this.picture = picture;
	}

	void fit() {
		setSize(picture.width(), picture.height());
		active = picture.isLoaded();
	}

	@Override
	protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		picture.extract(graphics, getX(), getY(), getWidth(), getHeight());
		if (active && isHoveredOrFocused()) graphics.outline(getX(), getY(), getWidth(), getHeight(), CommonColors.WHITE);
	}
}
