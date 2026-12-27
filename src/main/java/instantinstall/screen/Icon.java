package instantinstall.screen;

import instantinstall.modrinth.Project;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.narration.NarrationElementOutput;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.resources.ResourceLocation;

/** The icon of a mod. It is loaded when it is drawn for the first time. */
final class Icon extends AbstractWidget {

	private static final int SIZE = 32; // as in the vanilla lists
	private static final ResourceLocation UNKNOWN = ResourceLocation.withDefaultNamespace("textures/misc/unknown_pack.png");

	private final Project project;
	private final Pictures pictures;

	Icon(Project project, Pictures pictures) {
		super(0, 0, SIZE, SIZE, CommonComponents.EMPTY);
		this.project = project;
		this.pictures = pictures;
		active = false;
	}

	@Override
	protected void renderWidget(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
		Picture picture = pictures.icon(project, SIZE);
		ResourceLocation texture = picture.isLoaded() ? picture.texture() : UNKNOWN;
		graphics.blit(RenderPipelines.GUI_TEXTURED, texture, getX(), getY(), 0, 0, SIZE, SIZE, SIZE, SIZE);
	}

	@Override
	protected void updateWidgetNarration(NarrationElementOutput output) {}
}
