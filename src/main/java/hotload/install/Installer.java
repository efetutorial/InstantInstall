package hotload.install;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import hotload.inspection.ModFile;
import hotload.inspection.Support;
import hotload.modrinth.Project;
import hotload.screen.InstallerScreen;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Installs mods one by one. Everything except the work in the background is called by the render thread. */
public final class Installer {

	public enum State { AVAILABLE, WORKING, READY, AFTER_RESTART, FAILED }

	private static final Logger logger = LoggerFactory.getLogger("Hotload");
	private static final long STACK_SIZE = 8 * 1024 * 1024; // Mixin needs a deep stack, some systems give threads only 512 KB
	private static final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
		Thread thread = new Thread(null, task, "Hotload", STACK_SIZE);
		thread.setDaemon(true);
		return thread;
	});

	private static final Minecraft minecraft = Minecraft.getInstance();
	private static final Map<String, State> states = new HashMap<>();

	private Installer() {}

	public static State state(Project project) {
		State state = states.get(project.id());
		if (state != null) return state;
		return isLoaded(project) ? State.READY : State.AVAILABLE;
	}

	/** Modrinth does not know ids of mods, but they usually differ from its names only by the separator. */
	static boolean isLoaded(Project project) {
		String name = withoutSeparators(project.slug());
		return FabricLoader.getInstance().getAllMods().stream().anyMatch(mod -> withoutSeparators(mod.getMetadata().getId()).equals(name));
	}

	private static String withoutSeparators(String id) {
		return id.replaceAll("[-_]", "");
	}

	/** Called when the player is about to install the mod. */
	public static void prepare(Project project) {
		Downloader.find(project);
	}

	public static void install(Project project) {
		run(project, () -> Downloader.download(project), files -> {
			switch (files.stream().map(ModFile::support).max(Comparator.naturalOrder()).orElse(Support.ANY_TIME)) {
				case ANY_TIME -> load(project, files, () -> {});
				case WORLD_CLOSED -> loadWithoutWorld(project, files);
				case RESTART -> ask("restart", project, () -> save(project, files));
			}
		});
	}

	/** @param finished - called before the result is shown */
	private static void load(Project project, List<ModFile> files, Runnable finished) {
		run(project, () -> loadAndSave(files), isLoaded -> {
			finished.run();
			if (isLoaded) states.put(project.id(), State.READY);
			else ask("not_loaded", project, () -> save(project, files));
		});
	}

	private static void loadWithoutWorld(Project project, List<ModFile> files) {
		if (minecraft.level != null || minecraft.getSingleplayerServer() != null) {
			ask("world_open", project, () -> {
				minecraft.level.disconnect(ClientLevel.DEFAULT_QUIT_MESSAGE);
				minecraft.disconnectWithSavingScreen();
				minecraft.setScreen(new InstallerScreen(new TitleScreen()));
				loadWithoutWorld(project, files);
			});
			return;
		}
		Screen previous = minecraft.screen;
		minecraft.setScreen(new GenericMessageScreen(Component.translatable("hotload.loading", project.title()))); // no world can be opened from it
		load(project, files, () -> minecraft.setScreen(previous));
	}

	private static boolean loadAndSave(List<ModFile> files) {
		try {
			if (!files.isEmpty() && !NativeCore.load(files)) return false; // empty - everything is loaded already
			Downloader.save(files); // for the next start of the game
			return true;
		} catch (Exception | LinkageError e) {
			logger.error("Failed to load a mod", e);
			return false;
		}
	}

	private static void save(Project project, List<ModFile> files) {
		run(project, () -> {
			Downloader.save(files);
			return State.AFTER_RESTART;
		}, state -> states.put(project.id(), state));
	}

	private static <T> void run(Project project, Callable<T> work, Consumer<T> next) {
		states.put(project.id(), State.WORKING);
		CompletableFuture.supplyAsync(() -> {
			try {
				return work.call();
			} catch (Throwable e) {
				throw new CompletionException(e);
			}
		}, worker).whenCompleteAsync((result, error) -> {
			if (error == null) {
				next.accept(result);
				return;
			}
			logger.error("Failed to install {}", project.title(), error);
			states.put(project.id(), State.FAILED);
		}, minecraft);
	}

	private static void ask(String question, Project project, Runnable action) {
		String key = "hotload." + question;
		Screen previous = minecraft.screen;
		minecraft.setScreen(new ConfirmScreen(agreed -> {
			minecraft.setScreen(previous);
			if (agreed) action.run();
			else states.remove(project.id());
		}, Component.translatable(key + ".title", project.title()), Component.translatable(key + ".message"), Component.translatable(key + ".yes"), CommonComponents.GUI_CANCEL));
	}
}
