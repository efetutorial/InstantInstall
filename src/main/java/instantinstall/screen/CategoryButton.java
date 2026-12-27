package instantinstall.screen;

import instantinstall.modrinth.Category;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.util.CommonColors;

/** The name of a category with a picture in front of it. */
final class CategoryButton extends Button {

	static final int WIDTH = 96;
	private static final int ICON_SIZE = 16;
	private static final int PADDING = 4;

	private final Identifier icon;

	CategoryButton(Category category, int height, OnPress onPress) {
		super(0, 0, WIDTH, height, category.label(), onPress, DEFAULT_NARRATION);
		icon = category.icon();
	}

	@Override
	protected void extractContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
		extractDefaultSprite(graphics);
		graphics.blit(RenderPipelines.GUI_TEXTURED, icon, getX() + PADDING, getY() + (getHeight() - ICON_SIZE) / 2, 0, 0, ICON_SIZE, ICON_SIZE, ICON_SIZE, ICON_SIZE);
		Font font = Minecraft.getInstance().font;
		graphics.text(font, getMessage(), getX() + ICON_SIZE + 2 * PADDING, getY() + (getHeight() - font.lineHeight) / 2 + 1, active ? CommonColors.WHITE : CommonColors.LIGHT_GRAY);
	}
}
