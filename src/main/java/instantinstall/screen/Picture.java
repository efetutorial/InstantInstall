package instantinstall.screen;

import java.awt.image.BufferedImage;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

/** A picture from the internet. It has a texture only while it is shown. Used only by the render thread. */
final class Picture {

	private static int count;

	private final ResourceLocation location = ResourceLocation.fromNamespaceAndPath("instant-install", "picture/" + count++);
	private final int guiScale;
	private boolean isLoading = true;
	private BufferedImage image;
	private boolean hasTexture;

	Picture(int guiScale) {
		this.guiScale = guiScale;
	}

	/** @param image - null if it can't be shown */
	void finish(BufferedImage image) {
		this.image = image;
		isLoading = false;
	}

	boolean isLoading() {
		return isLoading;
	}

	boolean isLoaded() {
		return image != null;
	}

	int width() {
		return image == null ? 0 : Math.ceilDiv(image.getWidth(), guiScale);
	}

	int height() {
		return image == null ? 0 : Math.ceilDiv(image.getHeight(), guiScale);
	}

	/** The picture must be loaded. */
	ResourceLocation texture() {
		if (!hasTexture) {
			NativeImage pixels = new NativeImage(image.getWidth(), image.getHeight(), false);
			for (int y = 0; y < image.getHeight(); y++) {
				for (int x = 0; x < image.getWidth(); x++) pixels.setPixel(x, y, image.getRGB(x, y));
			}
			Minecraft.getInstance().getTextureManager().register(location, new DynamicTexture(location::toString, pixels));
			hasTexture = true;
		}
		return location;
	}

	void releaseTexture() {
		if (hasTexture) Minecraft.getInstance().getTextureManager().release(location);
		hasTexture = false;
	}

	/** Draws it in the middle of the rectangle. */
	void extract(GuiGraphics graphics, int x, int y, int width, int height) {
		if (!isLoaded()) return;
		int left = x + (width - width()) / 2;
		int top = y + (height - height()) / 2;
		graphics.blit(RenderPipelines.GUI_TEXTURED, texture(), left, top, 0, 0, width(), height(), width(), height());
	}
}
