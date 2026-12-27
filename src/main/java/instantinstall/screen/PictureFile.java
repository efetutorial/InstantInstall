package instantinstall.screen;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Iterator;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;

import com.twelvemonkeys.imageio.plugins.webp.WebPImageReaderSpi;

/** Reads PNG, JPEG, GIF (only its first frame) and WebP. */
final class PictureFile {

	private static final int MAX_PIXELS = 4096 * 4096; // needs 64 MB while it is scaled

	private PictureFile() {}

	/** @param maxScale - of the picture that has not reached the other limits */
	static BufferedImage read(byte[] file, int maxWidth, int maxHeight, double maxScale) throws IOException {
		BufferedImage image = read(file);
		double scale = Math.min(maxScale, Math.min((double) maxWidth / image.getWidth(), (double) maxHeight / image.getHeight()));
		int width = Math.max(1, (int) (image.getWidth() * scale));
		int height = Math.max(1, (int) (image.getHeight() * scale));
		return resize(image, width, height);
	}

	/** Cuts off the sides that do not fit into the proportions. */
	static BufferedImage readCover(byte[] file, int width, int height) throws IOException {
		BufferedImage image = read(file);
		int usedWidth = Math.clamp((long) image.getHeight() * width / height, 1, image.getWidth());
		int usedHeight = Math.clamp((long) image.getWidth() * height / width, 1, image.getHeight());
		BufferedImage middle = image.getSubimage((image.getWidth() - usedWidth) / 2, (image.getHeight() - usedHeight) / 2, usedWidth, usedHeight);
		return resize(middle, width, height);
	}

	private static BufferedImage resize(BufferedImage image, int width, int height) {
		while (image.getWidth() >= 2 * width && image.getHeight() >= 2 * height) { // the last step alone would skip pixels
			image = scale(image, image.getWidth() / 2, image.getHeight() / 2);
		}
		return scale(image, width, height);
	}

	private static BufferedImage read(byte[] file) throws IOException {
		try (ImageInputStream input = new MemoryCacheImageInputStream(new ByteArrayInputStream(file))) {
			Iterator<ImageReader> known = ImageIO.getImageReaders(input);
			ImageReader reader = known.hasNext() ? known.next() : new WebPImageReaderSpi().createReaderInstance(null); // Java does not know WebP
			try {
				reader.setInput(input);
				if ((long) reader.getWidth(0) * reader.getHeight(0) > MAX_PIXELS) throw new IOException("The picture is too large");
				return reader.read(0);
			} finally {
				reader.dispose();
			}
		}
	}

	private static BufferedImage scale(BufferedImage image, int width, int height) {
		BufferedImage scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
		Graphics2D graphics = scaled.createGraphics();
		graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
		graphics.drawImage(image, 0, 0, width, height, null);
		graphics.dispose();
		return scaled;
	}
}
