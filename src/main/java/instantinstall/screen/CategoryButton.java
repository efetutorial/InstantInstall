package instantinstall.screen;

import instantinstall.modrinth.Category;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.WidgetSprites;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.CommonColors;

/** The name of a category with a picture in front of it. */
final class CategoryButton extends Button {

	static final int WIDTH = 96;
	private static final int ICON_SIZE = 16;
	private static final WidgetSprites SPRITES = new WidgetSprites(
			ResourceLocation.withDefaultNamespace("widget/button"),
			ResourceLocation.withDefaultNamespace("widget/button_disabled"),
			ResourceLocation.withDefaultNamespace("widget/button_highlighted"));
	private static final int PADDING = 4;

	private final ResourceLocation icon;

	CategoryButton(Category category, int height, OnPress onPress) {
		super(0, 0, WIDTH, height, category.label(), onPress, DEFAULT_NARRATION);
		icon = category.icon();
	}

	@Override
	protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		graphics.blitSprite(RenderPipelines.GUI_TEXTURED, SPRITES.get(active, isHoveredOrFocused()), getX(), getY(), getWidth(), getHeight());
		graphics.blit(RenderPipelines.GUI_TEXTURED, icon, getX() + PADDING, getY() + (getHeight() - ICON_SIZE) / 2, 0, 0, ICON_SIZE, ICON_SIZE, ICON_SIZE, ICON_SIZE);
		Font font = Minecraft.getInstance().font;
		graphics.drawString(font, getMessage(), getX() + ICON_SIZE + 2 * PADDING, getY() + (getHeight() - font.lineHeight) / 2 + 1, active ? CommonColors.WHITE : CommonColors.LIGHT_GRAY);
	}
}
