package hotload;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;

import com.mojang.blaze3d.platform.NativeImage;
import com.twelvemonkeys.imageio.plugins.webp.WebPImageReaderSpi;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

/** Icons of the shown mods. Used only by the render thread. */
final class Icons {

	private static final Map<String, Identifier> textures = new HashMap<>(); // null while the icon is loading or if it is broken

	private Icons() {}

	static Identifier get(Project project) {
		if (!textures.containsKey(project.id())) {
			textures.put(project.id(), null);
			if (project.iconUrl() != null && !project.iconUrl().isEmpty()) load(project);
		}
		return textures.get(project.id());
	}

	private static void load(Project project) {
		Minecraft minecraft = Minecraft.getInstance();
		Modrinth.download(project.iconUrl()).thenApply(Icons::decode).thenAcceptAsync(image -> {
			if (!textures.containsKey(project.id())) {
				image.close(); // the screen is closed
				return;
			}
			Identifier id = Identifier.fromNamespaceAndPath("hotload", "icon/" + project.id().toLowerCase(Locale.ROOT));
			minecraft.getTextureManager().register(id, new DynamicTexture(id::toString, image));
			textures.put(project.id(), id);
		}, minecraft);
	}

	static void clear() {
		for (Identifier id : textures.values()) if (id != null) Minecraft.getInstance().getTextureManager().release(id);
		textures.clear();
	}

	private static NativeImage decode(byte[] file) {
		try {
			BufferedImage image = ImageIO.read(new ByteArrayInputStream(file));
			if (image == null) image = decodeWebP(file);
			NativeImage result = new NativeImage(image.getWidth(), image.getHeight(), false);
			for (int y = 0; y < image.getHeight(); y++) {
				for (int x = 0; x < image.getWidth(); x++) result.setPixel(x, y, image.getRGB(x, y));
			}
			return result;
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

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
