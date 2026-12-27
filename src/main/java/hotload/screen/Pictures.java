package hotload.screen;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;

import hotload.modrinth.Modrinth;
import hotload.modrinth.Project;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** The pictures of one screen. Used only by the render thread, except the reading of files. */
final class Pictures {

	private static final Logger logger = LoggerFactory.getLogger("Hotload");
	private static final double PIXELS_PER_UNIT = 2; // a unit of the GUI for two pixels: a page of Modrinth is about twice as wide as ours

	/** One thread, because a large picture needs a lot of memory until it is scaled. */
	private static final ExecutorService reader = Executors.newSingleThreadExecutor(task -> {
		Thread thread = new Thread(task, "Hotload pictures");
		thread.setDaemon(true);
		return thread;
	});

	private final Minecraft minecraft = Minecraft.getInstance();
	private final Map<Object, Picture> pictures = new HashMap<>();
	/** By the same ids. The window can change its size, that needs other pictures of the same files. */
	private final Map<String, CompletableFuture<byte[]>> files = new HashMap<>();
	private final Runnable loaded;

	/** @param loaded - called after every picture */
	Pictures(Runnable loaded) {
		this.loaded = loaded;
	}

	/** Starts to load the picture if it is new. It keeps its proportions and does not become larger than this. */
	Picture get(String url, int maxWidth, int maxHeight) {
		return get(url, () -> download(url), maxWidth, maxHeight);
	}

	Picture icon(Project project, int size) {
		byte[] local = project.icon();
		return get(project.id(), () -> local == null ? download(project.iconUrl()) : CompletableFuture.completedFuture(local), size, size);
	}

	/** Strange addresses fail in the background and not in the game. */
	private static CompletableFuture<byte[]> download(String url) {
		return CompletableFuture.supplyAsync(() -> Links.parse(url).orElseThrow(), reader).thenCompose(Modrinth::picture);
	}

	private Picture get(String id, Supplier<CompletableFuture<byte[]>> file, int maxWidth, int maxHeight) {
		int guiScale = (int) minecraft.getWindow().getGuiScale();
		return pictures.computeIfAbsent(List.of(id, maxWidth, maxHeight, guiScale), key -> {
			Picture picture = new Picture(guiScale);
			files.computeIfAbsent(id, k -> file.get()).thenApplyAsync(content -> read(content, maxWidth * guiScale, maxHeight * guiScale, guiScale / PIXELS_PER_UNIT), reader)
					.whenCompleteAsync((image, error) -> {
						if (error != null) logger.debug("Can't show the picture {}", id, error);
						picture.finish(image);
						loaded.run();
					}, minecraft);
			return picture;
		});
	}

	private static BufferedImage read(byte[] file, int maxWidth, int maxHeight, double maxScale) {
		try {
			return PictureFile.read(file, maxWidth, maxHeight, maxScale);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** They come back as soon as the pictures are shown again. */
	void releaseTextures() {
		pictures.values().forEach(Picture::releaseTexture);
	}
}
