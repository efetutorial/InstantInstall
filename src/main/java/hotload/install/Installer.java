package hotload.install;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import hotload.inspection.Compatibility;
import hotload.inspection.Compatibility.Conflict;
import hotload.inspection.ModFile;
import hotload.inspection.Support;
import hotload.modrinth.Modrinth;
import hotload.modrinth.Project;
import hotload.screen.InstallerScreen;
import hotload.settings.Setting;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Installs mods one by one. Everything except the work in the background is called by the render thread. */
public final class Installer {

	public enum State {

		AVAILABLE, WORKING, INSTALLED, OUTDATED, REMOVABLE, REMOVED, AFTER_RESTART, FAILED;

		/** Whether the player can do something with the mod. */
		public boolean isActive() {
			return this == AVAILABLE || this == OUTDATED || this == REMOVABLE || this == FAILED;
		}
	}

	private static final Logger logger = LoggerFactory.getLogger("Hotload");
	private static final long STACK_SIZE = 8 * 1024 * 1024; // Mixin needs a deep stack, some systems give threads only 512 KB
	private static final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
		Thread thread = new Thread(null, task, "Hotload", STACK_SIZE);
		thread.setDaemon(true);
		return thread;
	});

	private static final Minecraft minecraft = Minecraft.getInstance();
	private static final Map<String, State> states = new HashMap<>();
	/** Ids of mods that are still loaded, but not in the folder anymore. */
	private static final Set<String> removed = new HashSet<>();

	private Installer() {}

	public static State state(Project project) {
		State state = states.get(project.id());
		if (state != null) return state;
		Library.Entry entry = Library.get(project.id());
		if (entry != null) return entry.update() == null ? State.REMOVABLE : State.OUTDATED;
		return isLoaded(project) ? State.INSTALLED : State.AVAILABLE; // a part of another mod can't be removed
	}

	/** Modrinth does not know ids of mods, but they usually differ from its names only by the separator. */
	static boolean isLoaded(Project project) {
		String name = withoutSeparators(project.slug());
		return FabricLoader.getInstance().getAllMods().stream().anyMatch(mod -> withoutSeparators(mod.getMetadata().getId()).equals(name));
	}

	private static String withoutSeparators(String id) {
		return id.replaceAll("[-_]", "");
	}

	/** Looks what is in the mods folder. */
	public static CompletableFuture<Void> refresh() {
		return Library.refresh().whenComplete((nothing, error) -> {
			if (error != null) logger.warn("Can't find out which mods are installed: {}", error.toString());
		});
	}

	public static CompletableFuture<List<Project>> installed() {
		return Library.refresh().thenCompose(nothing -> Modrinth.projects(Library.projects()));
	}

	/** Called when the player is about to do something with the mod. */
	public static void prepare(Project project) {
		if (state(project) != State.REMOVABLE) Downloader.find(project);
	}

	/** Does what the state of the mod allows. */
	public static void act(Project project) {
		if (state(project) == State.REMOVABLE) remove(project);
		else install(project);
	}

	private static void remove(Project project) {
		Library.Entry entry = Library.get(project.id());
		List<Conflict> dependents = Compatibility.without(entry.modId(), removed);
		if (!dependents.isEmpty()) {
			refuse("needed", project, dependents);
			return;
		}
		ask("remove", project, "", () -> run(project, () -> {
			NativeCore.turnOff(List.of(entry.modId()));
			ModsFolder.delete(entry.jar());
			return State.REMOVED;
		}, state -> {
			removed.add(entry.modId());
			states.put(project.id(), state);
		}));
	}

	private static void install(Project project) {
		boolean isUpdate = Library.updateFor(project).isPresent();
		run(project, () -> Downloader.download(project, isUpdate), files -> {
			List<Conflict> conflicts = Compatibility.afterRestart(files);
			List<ModFile> libraries = files.isEmpty() ? files : files.subList(0, files.size() - 1);
			if (!conflicts.isEmpty()) refuse("conflict", project, conflicts); // Fabric would not start the game
			else if (libraries.isEmpty() || !Setting.ASK_ABOUT_LIBRARIES.isOn()) install(project, files, isUpdate);
			else ask("libraries", project, Dialogs.names(libraries), () -> install(project, files, isUpdate));
		});
	}

	private static void install(Project project, List<ModFile> files, boolean isUpdate) {
		if (isUpdate) { // the old version is loaded
			save(project, files);
			return;
		}
		Support needed = files.stream().map(ModFile::support).max(Comparator.naturalOrder()).orElse(Support.ANY_TIME);
		if (!Compatibility.now(files).isEmpty()) needed = Support.RESTART; // an older version of a library is loaded
		switch (needed) {
			case ANY_TIME -> load(project, files, isLoaded -> {});
			case WORLD_CLOSED -> loadWithoutWorld(project, files);
			case RESTART -> ask("restart", project, "", () -> save(project, files));
		}
	}

	/** @param finished - called before the result is shown, with whether the mod works */
	private static void load(Project project, List<ModFile> files, Consumer<Boolean> finished) {
		run(project, () -> loadAndSave(files), isLoaded -> {
			finished.accept(isLoaded);
			if (isLoaded) refresh().whenCompleteAsync((nothing, error) -> showInstalled(project), minecraft);
			else ask("not_loaded", project, "", () -> save(project, files));
		});
	}

	private static void showInstalled(Project project) {
		if (Library.get(project.id()) == null) states.put(project.id(), State.INSTALLED);
		else states.remove(project.id()); // the library knows more
	}

	private static void loadWithoutWorld(Project project, List<ModFile> files) {
		if (minecraft.level == null && minecraft.getSingleplayerServer() == null) {
			loadOnEmptyScreen(project, files, () -> {});
			return;
		}
		ask("world_open", project, "", () -> {
			IntegratedServer server = minecraft.getSingleplayerServer();
			String world = server == null ? null : server.getWorldPath(LevelResource.ROOT).normalize().getFileName().toString();
			minecraft.level.disconnect(ClientLevel.DEFAULT_QUIT_MESSAGE);
			minecraft.disconnectWithSavingScreen(); // saves it
			Screen title = new TitleScreen();
			minecraft.setScreen(new InstallerScreen(title));
			loadOnEmptyScreen(project, files, () -> {
				if (world != null && Setting.REOPEN_WORLD.isOn()) minecraft.createWorldOpenFlows().openWorld(world, () -> minecraft.setScreen(title));
			});
		});
	}

	/** No world can be opened from this screen. */
	private static void loadOnEmptyScreen(Project project, List<ModFile> files, Runnable loaded) {
		Screen previous = minecraft.screen;
		minecraft.setScreen(new GenericMessageScreen(Component.translatable("hotload.loading", project.title())));
		load(project, files, isLoaded -> {
			minecraft.setScreen(previous);
			if (isLoaded) loaded.run();
		});
	}

	private static boolean loadAndSave(List<ModFile> files) {
		try {
			if (!files.isEmpty() && !NativeCore.load(files)) return false; // empty - everything is loaded already
			ModsFolder.save(files); // for the next start of the game
			return true;
		} catch (Exception | LinkageError e) {
			logger.error("Failed to load a mod", e);
			return false;
		}
	}

	private static void save(Project project, List<ModFile> files) {
		run(project, () -> {
			ModsFolder.save(files);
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

	private static void ask(String question, Project project, String details, Runnable action) {
		Dialogs.ask(question, project, details, action, () -> states.remove(project.id()));
	}

	private static void refuse(String reason, Project project, List<Conflict> conflicts) {
		states.remove(project.id());
		Dialogs.show(reason, project, conflicts);
	}
}
