package hotload.screen;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

import com.mojang.blaze3d.platform.NativeImage;
import com.twelvemonkeys.imageio.plugins.webp.WebPImageReaderSpi;
import hotload.modrinth.Modrinth;
import hotload.modrinth.Project;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.FaviconTexture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Icons of the shown mods. Used only by the render thread. */
final class Icons {

	private static final Logger logger = LoggerFactory.getLogger("Hotload");
	private static final int SIZE = 64; // FaviconTexture accepts no other
	private static final Map<String, FaviconTexture> textures = new HashMap<>();

	private Icons() {}

	/** The texture shows the icon of an unknown server until the right one is loaded. */
	static FaviconTexture get(Project project) {
		return textures.computeIfAbsent(project.id(), id -> {
			FaviconTexture texture = FaviconTexture.forServer(Minecraft.getInstance().getTextureManager(), "hotload/" + id);
			if (project.icon() != null) load(project, CompletableFuture.completedFuture(project.icon()), texture);
			else if (project.iconUrl() != null && !project.iconUrl().isEmpty()) load(project, Modrinth.download(project.iconUrl(), size -> {}), texture);
			return texture;
		});
	}

	private static void load(Project project, CompletableFuture<byte[]> file, FaviconTexture texture) {
		file.thenApplyAsync(Icons::decode).thenAcceptAsync(image -> {
			if (textures.get(project.id()) == texture) texture.upload(image);
			else image.close(); // the screen is closed
		}, Minecraft.getInstance()).exceptionally(error -> {
			logger.warn("Can't load the icon of {}: {}", project.title(), error.toString());
			return null;
		});
	}

	static void clear() {
		textures.values().forEach(FaviconTexture::close);
		textures.clear();
	}

	private static NativeImage decode(byte[] file) {
		try {
			BufferedImage image = ImageIO.read(new ByteArrayInputStream(file));
			if (image == null) image = decodeWebP(file);
			BufferedImage scaled = scale(image);
			NativeImage result = new NativeImage(SIZE, SIZE, false);
			for (int y = 0; y < SIZE; y++) {
				for (int x = 0; x < SIZE; x++) result.setPixel(x, y, scaled.getRGB(x, y));
			}
			return result;
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	private static BufferedImage scale(BufferedImage image) {
		BufferedImage scaled = new BufferedImage(SIZE, SIZE, BufferedImage.TYPE_INT_ARGB);
		Graphics2D graphics = scaled.createGraphics();
		graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
		graphics.drawImage(image, 0, 0, SIZE, SIZE, null);
		graphics.dispose();
		return scaled;
	}

	/** Java itself does not know this format, and Modrinth uses it for most icons. */
	private static BufferedImage decodeWebP(byte[] file) throws IOException {
		ImageReader reader = new WebPImageReaderSpi().createReaderInstance(null);
		try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(file))) {
			reader.setInput(input);
			return reader.read(0);
		} finally {
			reader.dispose();
		}
	}
}
