package instantinstall.install;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import instantinstall.inspection.Compatibility.Conflict;
import instantinstall.inspection.ModFile;
import instantinstall.inspection.Support;
import instantinstall.modrinth.Kind;
import instantinstall.modrinth.Modrinth;
import instantinstall.modrinth.Project;
import instantinstall.modrinth.Version;
import instantinstall.modrinth.Version.Dependency;
import instantinstall.screen.InstallerScreen;
import instantinstall.screen.ProjectScreen;
import instantinstall.settings.Setting;
import modinjector.game.Game;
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

/** Installs mods and packs one by one. Everything except the work in the background is called by the render thread. */
public final class Installer {

	public enum State {

		AVAILABLE, WAITING, WORKING, INSTALLED, OUTDATED, UP_TO_DATE, TURNED_OFF, REMOVED, AFTER_RESTART, FAILED;

		/** Whether the main button of the mod does something. */
		public boolean isActive() {
			return this == AVAILABLE || this == FAILED || this == OUTDATED || this == TURNED_OFF;
		}

		public boolean isInFolder() {
			return this == OUTDATED || this == UP_TO_DATE || this == TURNED_OFF;
		}
	}

	/** @param conflicts - see {@link ModSwitch#afterRestart} */
	private record Download(List<ModFile> files, List<Conflict> conflicts) {

		Download(List<ModFile> files) throws IOException {
			this(files, ModSwitch.afterRestart(files));
		}
	}

	/** @param needs - mods that the player does not have */
	private record Pack(List<Project> needs, Path file) {}

	private interface PackChange {

		void run() throws IOException;
	}

	private static final Logger logger = LoggerFactory.getLogger("Instant Install");
	private static final long STACK_SIZE = 8 * 1024 * 1024; // Mixin needs a deep stack, some systems give threads only 512 KB
	private static final ExecutorService worker = Executors.newSingleThreadExecutor(task -> {
		Thread thread = new Thread(null, task, "Instant Install", STACK_SIZE);
		thread.setDaemon(true);
		return thread;
	});

	private static final Minecraft minecraft = Minecraft.getInstance();
	private static final Map<String, State> states = new HashMap<>();
	private static final Queue<Project> waiting = new ArrayDeque<>();
	/** Downloaded mods that go on when the player can be asked. */
	private static final Queue<Runnable> downloaded = new ConcurrentLinkedQueue<>();
	/** The folder of the world to open again when all mods are ready. */
	private static String closedWorld;

	private Installer() {}

	public static State state(Project project) {
		if (waiting.stream().anyMatch(other -> other.key().equals(project.key()))) return State.WAITING;
		State state = states.get(project.key());
		if (state != null) return state;
		Library.Entry entry = Library.get(project);
		if (entry != null && !entry.isOn()) return State.TURNED_OFF;
		if (entry != null) return entry.update() == null ? State.UP_TO_DATE : State.OUTDATED;
		return project.isMod() && isLoaded(project) ? State.INSTALLED : State.AVAILABLE; // a part of another mod can't be removed
	}

	/** Whether the mod is off now, but its file is still on. */
	public static boolean hasCrashed(Project project) {
		Library.Entry entry = Library.get(project);
		return entry != null && entry.isOn() && NativeCore.hasCrashed(entry.modId());
	}

	/** Nothing if the mod is not being downloaded right now. */
	public static Optional<Progress> progress(Project project) {
		return Downloader.progress(project).filter(progress -> state(project) == State.WORKING);
	}

	/** Modrinth does not know ids of mods, but they usually differ from its names only by the separator. */
	static boolean isLoaded(Project project) {
		String name = withoutSeparators(project.slug());
		return FabricLoader.getInstance().getAllMods().stream().anyMatch(mod -> withoutSeparators(mod.getMetadata().getId()).equals(name));
	}

	private static String withoutSeparators(String id) {
		return id.replace("-", "").replace("_", "");
	}

	/** Looks which files the player has. */
	public static CompletableFuture<Void> refresh() {
		return Library.refresh().whenCompleteAsync((nothing, error) -> {
			if (error != null) logger.warn("Can't find out which mods are installed: {}", error.toString());
			states.entrySet().removeIf(state -> state.getValue() == State.INSTALLED && Library.has(state.getKey())); // it knows more
		}, Game::execute);
	}

	public static CompletableFuture<List<Project>> installed(Kind kind) {
		return Library.refresh().thenCompose(nothing -> Library.projects(kind));
	}

	/** Called when the player is about to do something with the mod. */
	public static void prepare(Project project) {
		if (project.isMod() && !project.isLocal() && state(project) != State.UP_TO_DATE) Downloader.find(project);
	}

	public static void remove(Project project) {
		Library.Entry entry = Library.get(project);
		if (!project.isMod()) {
			ask("remove_pack", project, "", () -> change(project, () -> {
				Packs.turnOff(project.kind(), entry.file());
				ModsFolder.delete(entry.file());
			}));
			return;
		}
		run(project, () -> ModSwitch.plan(entry.modId()), plan -> {
			if (!plan.isPossible() || !plan.needs().isEmpty()) keep(project, plan);
			else ask("remove", project, "", () -> run(project, () -> {
				ModSwitch.remove(plan, entry.modId());
				return State.REMOVED;
			}, state -> states.put(project.key(), state)));
		});
	}

	public static void turnOff(Project project) {
		if (!project.isMod()) {
			change(project, () -> Packs.turnOff(project.kind(), Library.get(project).file()));
			return;
		}
		run(project, () -> ModSwitch.plan(Library.get(project).modId()), plan -> {
			if (!plan.isPossible()) keep(project, plan);
			else if (plan.needs().isEmpty()) turnOff(project, plan);
			else ask("dependents", project, Dialogs.names(plan.dependents()), () -> turnOff(project, plan));
		});
	}

	private static void turnOff(Project project, ModSwitch.Plan plan) {
		Runnable action = () -> run(project, () -> {
			ModSwitch.turnOff(plan);
			return plan;
		}, done -> showChanges(project));
		if (plan.isLive()) action.run();
		else ask("still_works", project, "", action);
	}

	public static void turnOn(Project project) {
		Library.Entry entry = Library.get(project);
		if (!project.isMod()) {
			change(project, () -> Packs.turnOn(project.kind(), entry.file()));
			return;
		}
		if (!FabricLoader.getInstance().isModLoaded(entry.modId())) { // it was off when the game started
			run(project, () -> new Download(List.of(ModsFolder.read(entry.file()))), download -> check(project, download, false), downloaded::add);
			return;
		}
		run(project, () -> {
			ModSwitch.turnOn(List.of(entry.modId()));
			return entry;
		}, done -> showChanges(project));
	}

	/** @param agreed - gets the dropped mods if the player wants to install them */
	public static void drop(List<Path> jars, Consumer<List<Project>> agreed) {
		LocalMods.ask(jars, mods -> {
			waiting.addAll(mods);
			agreed.accept(mods);
		});
	}

	/** Called every tick. Mods are installed one after another, because each of them can have questions or close the world. */
	public static void installWaiting() {
		Screen screen = minecraft.screen;
		if (screen instanceof TitleScreen || minecraft.level != null) closedWorld = null; // the player has decided otherwise
		boolean canAsk = screen == null || screen instanceof InstallerScreen || screen instanceof ProjectScreen || screen instanceof TitleScreen; // others are questions or a world that is being opened
		if (!canAsk) return;
		if (!downloaded.isEmpty()) downloaded.poll().run();
		else if (states.containsValue(State.WORKING)) return;
		else if (!waiting.isEmpty()) install(waiting.poll());
		else if (closedWorld != null) minecraft.createWorldOpenFlows().openWorld(closedWorld, () -> minecraft.setScreen(new TitleScreen()));
	}

	public static void install(Project project) {
		if (!project.isMod()) {
			installPack(project);
			return;
		}
		boolean isUpdate = project.isLocal() ? LocalMods.isOtherVersionLoaded(project) : Library.updateFor(project).isPresent();
		run(project, () -> new Download(Downloader.download(project, isUpdate)), download -> check(project, download, isUpdate), downloaded::add);
	}

	private static void installPack(Project project) {
		Library.Entry old = Library.get(project);
		run(project, () -> {
			Version version = Library.updateFor(project).or(() -> Downloader.newestOf(Modrinth.versions(project).join())).orElseThrow();
			return new Pack(modsFor(project, version), Downloader.downloadPack(project, version));
		}, pack -> {
			change(project, () -> {
				if (old == null) Packs.turnOn(project.kind(), pack.file());
				else Packs.replace(project.kind(), old.file(), pack.file());
			});
			if (!pack.needs().isEmpty()) Dialogs.ask("libraries", project.title(),
					Component.literal(pack.needs().stream().map(Project::title).collect(Collectors.joining(", "))), () -> waiting.addAll(pack.needs()), () -> {});
		});
	}

	/** Mods without which the pack does nothing. */
	private static List<Project> modsFor(Project pack, Version version) {
		List<String> ids = new ArrayList<>(version.dependencies().stream().filter(Dependency::isRequired).map(Dependency::projectId).toList());
		if (pack.kind() == Kind.SHADER) ids.add("iris");
		return Modrinth.projects(ids).join().stream().filter(project -> project.isMod() && !isLoaded(project)).toList();
	}

	/** Changes files or settings of a pack. */
	private static void change(Project project, PackChange change) {
		try {
			change.run();
			refresh().whenComplete((nothing, error) -> states.remove(project.key()));
		} catch (IOException | RuntimeException e) {
			fail(project, e);
		}
	}

	/** Updates outdated mods one after another and shows the results. A mod with a conflict or a question stays as it is. */
	public static void updateAll(List<Project> projects) {
		List<Project> outdated = projects.stream().filter(project -> state(project) == State.OUTDATED).toList();
		if (outdated.stream().noneMatch(Project::isMod)) {
			outdated.forEach(Installer::install);
			return;
		}
		CompletableFuture<?>[] updates = outdated.stream().map(project -> run(project, () -> {
			List<ModFile> files = Downloader.download(project, true);
			boolean hasQuestion = files.size() > 1 && Setting.ASK_ABOUT_LIBRARIES.isOn();
			return hasQuestion || !ModSwitch.afterRestart(files).isEmpty() ? State.OUTDATED : ModSwitch.update(files);
		}, state -> showUpdate(project, state))).toArray(CompletableFuture[]::new);
		CompletableFuture.allOf(updates)
				.whenCompleteAsync((nothing, error) -> Dialogs.showUpdates(outdated.stream().collect(Collectors.groupingBy(Installer::state))), Game::execute);
	}

	private static void showUpdate(Project project, State result) {
		states.put(project.key(), result);
		if (result.isInFolder()) showChanges(project);
	}

	private static void check(Project project, Download download, boolean isUpdate) {
		List<ModFile> files = download.files();
		List<ModFile> libraries = files.stream().filter(file -> file != files.getLast() && !LocalMods.isDropped(file)).toList();
		if (!download.conflicts().isEmpty()) refuse("conflict", project, download.conflicts()); // Fabric would not start the game
		else if (libraries.isEmpty() || !Setting.ASK_ABOUT_LIBRARIES.isOn()) install(project, files, isUpdate);
		else ask("libraries", project, Dialogs.names(libraries.stream().map(ModFile::metadata)), () -> install(project, files, isUpdate));
	}

	private static void install(Project project, List<ModFile> files, boolean isUpdate) {
		if (isUpdate) {
			run(project, () -> ModSwitch.update(files), state -> showUpdate(project, state));
			return;
		}
		Support needed = files.stream().filter(file -> !file.isLoaded()).map(ModFile::support).reduce(Support.ANY_TIME, Support::and);
		if (!ModSwitch.fitNow(files, Set.of())) needed = Support.RESTART; // another version of a library is loaded
		switch (needed) {
			case ANY_TIME, UNCERTAIN -> load(project, files, () -> loadAndSave(files), isLoaded -> {});
			case WORLD_CLOSED -> loadWithoutWorld(project, files);
			case WORLD_CLOSED_UNCERTAIN -> {
				if (minecraft.level == null && minecraft.getSingleplayerServer() == null) loadOnEmptyScreen(project, files, null);
				else ask("restart", project, "", () -> save(project, files));
			}
			case RESTART -> ask("restart", project, "", () -> save(project, files));
		}
	}

	/** @param finished - called before the result is shown, with whether the mod works */
	private static CompletableFuture<Boolean> load(Project project, List<ModFile> files, Callable<Boolean> work, Consumer<Boolean> finished) {
		return run(project, work, isLoaded -> {
			finished.accept(isLoaded);
			if (isLoaded) showChanges(project);
			else ask("not_loaded", project, "", () -> save(project, files));
		});
	}

	private static void showChanges(Project project) {
		refresh().whenComplete((nothing, error) -> showInstalled(project));
	}

	private static void showInstalled(Project project) {
		LocalMods.forget(project);
		if (Library.get(project) == null) states.put(project.key(), State.INSTALLED);
		else states.remove(project.key()); // the library knows more
	}

	private static void loadWithoutWorld(Project project, List<ModFile> files) {
		if (minecraft.level == null && minecraft.getSingleplayerServer() == null) {
			loadOnEmptyScreen(project, files, null);
			return;
		}
		IntegratedServer server = minecraft.getSingleplayerServer();
		String world = server == null ? null : server.getWorldPath(LevelResource.ROOT).normalize().getFileName().toString();
		String backup = Component.translatable("instant-install.world_open." + (backsUp(world) ? "backup" : "no_backup")).getString();
		ask("world_open", project, backup, () -> {
			minecraft.level.disconnect(ClientLevel.DEFAULT_QUIT_MESSAGE);
			minecraft.disconnectWithSavingScreen(); // saves it
			minecraft.setScreen(new InstallerScreen(new TitleScreen()));
			if (Setting.REOPEN_WORLD.isOn()) closedWorld = world;
			loadOnEmptyScreen(project, files, world);
		});
	}

	private static boolean backsUp(String world) {
		return world != null && Setting.BACK_UP_WORLD.isOn();
	}

	/**
	 * No world can be opened from this screen.
	 *
	 * @param world - the folder of the world that was open, null if there was none
	 */
	private static void loadOnEmptyScreen(Project project, List<ModFile> files, String world) {
		Screen previous = minecraft.screen;
		String message = backsUp(world) ? "instant-install.backing_up" : "instant-install.loading";
		minecraft.setScreen(new GenericMessageScreen(Component.translatable(message, project.title())));
		load(project, files, () -> {
			if (backsUp(world)) Backups.make(world); // if this fails, the mod is not loaded
			return loadAndSave(files);
		}, isLoaded -> minecraft.setScreen(previous)).exceptionally(error -> { // it may work, but was not saved
			minecraft.setScreen(previous);
			return null;
		});
	}

	/** Mods that are loaded, but may be off. */
	static List<String> neededBy(List<ModFile> files) {
		return files.stream().map(ModFile::metadata).flatMap(ModSwitch::needs).toList();
	}

	/** @return false if the mods can't be loaded. If only saving fails, throws: they work, but there is nothing to ask about */
	private static boolean loadAndSave(List<ModFile> files) throws IOException {
		try {
			List<ModFile> added = files.stream().filter(file -> !file.isLoaded()).toList(); // others are loaded, but not saved
			Stream<String> known = files.stream().filter(ModFile::isLoaded).map(ModFile::id);
			ModSwitch.turnOn(Stream.concat(known, neededBy(files).stream()).toList());
			if (!added.isEmpty() && !NativeCore.load(added)) return false;
		} catch (Exception | LinkageError e) {
			logger.error("Failed to load a mod", e);
			return false;
		}
		ModsFolder.save(files); // for the next start of the game
		return true;
	}

	private static void save(Project project, List<ModFile> files) {
		run(project, () -> {
			ModSwitch.turnOn(neededBy(files));
			ModsFolder.save(files);
			return State.AFTER_RESTART;
		}, state -> {
			states.put(project.key(), state);
			LocalMods.forget(project);
		});
	}

	/** Before a profile is used: other versions of mods may start then. */
	static void forgetRestarts() {
		states.values().removeIf(state -> state == State.AFTER_RESTART);
	}

	private static <T> CompletableFuture<T> run(Project project, Callable<T> work, Consumer<T> next) {
		return run(project, work, next, Game::execute);
	}

	private static <T> CompletableFuture<T> run(Project project, Callable<T> work, Consumer<T> next, Executor executor) {
		states.put(project.key(), State.WORKING);
		return inBackground(work).thenApplyAsync(result -> {
			next.accept(result);
			return result;
		}, executor).whenCompleteAsync((result, error) -> {
			if (error != null) fail(project, error);
		}, Game::execute);
	}

	private static void fail(Project project, Throwable error) {
		logger.error("Failed to install, update or change {}", project.title(), error);
		states.put(project.key(), State.FAILED);
	}

	static <T> CompletableFuture<T> inBackground(Callable<T> work) {
		return CompletableFuture.supplyAsync(() -> {
			try {
				return work.call();
			} catch (Throwable e) {
				throw new CompletionException(e);
			}
		}, worker);
	}

	private static void ask(String question, Project project, String details, Runnable action) {
		Dialogs.ask(question, project.title(), Component.literal(details), action, () -> states.remove(project.key()));
	}

	private static void keep(Project project, ModSwitch.Plan plan) {
		refuse(plan.needs().isEmpty() ? "itself" : "needed", project, plan.needs());
	}

	private static void refuse(String reason, Project project, List<Conflict> conflicts) {
		states.remove(project.key());
		Dialogs.show(reason, project, conflicts);
	}
}
