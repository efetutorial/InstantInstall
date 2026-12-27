package instantinstall.screen;

import java.awt.image.BufferedImage;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;

/** A picture from the internet. It has a texture only while it is shown. Used only by the render thread. */
final class Picture {

	private static int count;

	private final Identifier location = Identifier.fromNamespaceAndPath("instant-install", "picture/" + count++);
	private final int guiScale;
	private boolean isLoading = true;
	private BufferedImage image;
	private TextureResources resources;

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
	Identifier texture() {
		if (resources == null) {
			NativeImage pixels = new NativeImage(image.getWidth(), image.getHeight(), false);
			for (int y = 0; y < image.getHeight(); y++) {
				for (int x = 0; x < image.getWidth(); x++) pixels.setPixel(x, y, image.getRGB(x, y));
			}
			try (pixels) {
				resources = TextureResources.from2dImage(location::toString, pixels);
			}
			Minecraft.getInstance().getTextureManager().registerProvider(location, new ExternalTextureProvider(resources));
		}
		return location;
	}

	void releaseTexture() {
		if (resources == null) return;
		Minecraft.getInstance().getTextureManager().release(location);
		resources.close();
		resources = null;
	}

	/** Draws it in the middle of the rectangle. */
	void extract(GuiGraphicsExtractor graphics, int x, int y, int width, int height) {
		if (!isLoaded()) return;
		int left = x + (width - width()) / 2;
		int top = y + (height - height()) / 2;
		graphics.blit(GuiPipeline.TEXTURED, texture(), left, top, 0, 0, width(), height(), width(), height());
	}
}
