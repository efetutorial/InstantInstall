package modinjector.game;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.regex.Pattern;

import net.fabricmc.loader.impl.discovery.ModCandidateImpl;
import org.objectweb.asm.Type;

import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.bytecode.Reflection.get;
import static modinjector.bytecode.Reflection.invoke;
import static modinjector.game.Game.attempt;

/** Reloads resources in the background: unlike F3 + T, the game stays on the screen. */
public final class ResourceReload {

	/** What the game reads only once. {@link Assets} is enough for everything else. */
	private static final Pattern PREPARED = Pattern.compile(
			"assets/[^/]+/(sounds\\.json|(atlases|blockstates|equipment|font|items|models"
			+ "|particles|post_effect|shaders|waypoint_style)/.+"
			+ "|textures/(block|item|gui/sprites|particle|painting|mob_effect|map/decorations|trims)/.+)");

	/** Files of a slow listener. The others need little time or depend on each other. */
	private static final Pattern SOUNDS = Pattern.compile("assets/[^/]+/sounds(\\.json|/.+)");

	/** Packages with the code that prepares the terrain, of the game and of mods that replace it. */
	private static final Pattern TERRAIN = Pattern.compile("/render(er)?/(chunk|block)/|/LevelRenderer$");

	/** The package with the code of particles. */
	private static final String PARTICLES = "net/minecraft/client/particle/";

	private static volatile boolean isRunning, isReloading, isNeeded;

	/** Of the mods that wait for the next reload, used by the client thread. */
	private static final List<String> newFiles = new ArrayList<>();
	private static final Set<Class<?>> newChanges = new HashSet<>();

	/** Whether new mods may still lack what they read from their files. */
	public static boolean isRunning() {
		return isRunning;
	}

	/** Called before the first frame with new mods. */
	public static void expect() {
		isRunning = true;
	}

	/** Number of registered client resource reload listeners (vanilla + Fabric API), to detect newly added ones. */
	public static int listenerCount() {
		int count = 0;
		try {
			count += ((List<?>) get(get(Game.client(), "resourceManager"), "listeners")).size();
			Object clientPacks = get(findClass("net/minecraft/server/packs/PackType"), "CLIENT_RESOURCES");
			try {
				Object v1 = invoke(findClass("net/fabricmc/fabric/impl/resource/ResourceLoaderImpl"), "get", clientPacks);
				count += ((Map<?, ?>) get(v1, "addedReloaders")).size();
			} catch (ReflectiveOperationException ignored) {}
			try {
				Object v0 = invoke(findClass("net/fabricmc/fabric/impl/resource/loader/ResourceManagerHelperImpl"), "get", clientPacks);
				count += ((Collection<?>) get(v0, "addedListenerIds")).size();
			} catch (ReflectiveOperationException ignored) {}
		} catch (ReflectiveOperationException ignored) {}
		return count;
	}

	/** @param changed - classes that the mods change */
	public static void run(Map<ModCandidateImpl, Map<String, byte[]>> mods, Set<Class<?>> changed, boolean hasNewEntries, int oldListeners) throws ReflectiveOperationException {
		List<String> files = mods.values().stream().flatMap(mod -> mod.keySet().stream()).toList();
		boolean hasData = files.stream().anyMatch(name -> name.startsWith("data/"));
		boolean hasAssets = hasNewEntries || contain(files, PREPARED) || listenerCount() > oldListeners;
		Object client = Game.client(), server = Game.server();
		if (hasData && server != null) ((Executor) server).execute(() -> attempt(() -> reloadData(server)));
		if (hasAssets) Game.execute(() -> {
			newFiles.addAll(files);
			newChanges.addAll(changed);
			isNeeded = true;
			startNext();
		});
		else isRunning = isReloading || isNeeded;
	}

	/** Two reloads at once would break each other. */
	static void startNext() {
		if (isNeeded && !isReloading) Registries.ifClosed(() -> reloadAssets(Game.client()));
	}

	private static boolean contain(List<String> files, Pattern pattern) {
		return files.stream().anyMatch(pattern.asMatchPredicate());
	}

	private static void reloadData(Object server) throws ReflectiveOperationException {
		Object packs = invoke(server, "getPackRepository");
		invoke(packs, "reload");
		Collection<?> selected = new ArrayList<>((Collection<?>) invoke(packs, "getSelectedIds"));
		// on the server thread this method blocks until the end, so it is called from another one
		CompletableFuture.supplyAsync(() -> {
			try {
				return (CompletableFuture<?>) invoke(server, "reloadResources", selected);
			} catch (ReflectiveOperationException e) {
				throw new IllegalStateException(e);
			}
		}).thenCompose(future -> future).whenComplete((result, e) -> report("Recipes, tags and loot tables", e));
	}

	private static void reloadAssets(Object client) throws ReflectiveOperationException {
		List<String> files = List.copyOf(newFiles);
		Set<Class<?>> changed = Set.copyOf(newChanges);
		newFiles.clear();
		newChanges.clear();
		isNeeded = isRunning = false;
		if (findClass("net/minecraft/client/gui/screens/LoadingOverlay").isInstance(invoke(client, "getOverlay"))) {
			invoke(client, "reloadResourcePacks"); // the game is already reloading, it will do this once more
			return;
		}
		registerItemModels(client);
		Object packs = get(client, "resourcePackRepository");
		invoke(packs, "reload");
		List<?> opened = (List<?>) invoke(packs, "openAllSelected");
		Executor background = (Executor) invoke(findClass("net/minecraft/Util"), "backgroundExecutor");
		Object manager = get(client, "resourceManager"), initialTask = get(client.getClass(), "RESOURCE_RELOAD_INITIAL_TASK");
		@SuppressWarnings("unchecked")
		List<Object> listeners = (List<Object>) get(manager, "listeners"), all = List.copyOf(listeners);
		listeners.removeAll(unneeded(client, files, changed));
		Object reload;
		try {
			reload = invoke(manager, "createReload", background, (Executor) Game::execute, initialTask, opened);
		} finally {
			listeners.clear();
			listeners.addAll(all);
		}
		int openings = Registries.openings();
		isRunning = isReloading = true;
		((CompletableFuture<?>) invoke(reload, "done")).whenCompleteAsync((result, e) -> {
			isReloading = false;
			boolean isDisturbed = e != null && openings != Registries.openings(); // it has seen only a part of what another mod adds
			if (isDisturbed) {
				newFiles.addAll(files);
				newChanges.addAll(changed);
				isNeeded = true;
			}
			isRunning = isNeeded;
			if (e == null) attempt(ResourceReload::redrawTerrain);
			if (!isDisturbed) report("Models, textures and sounds", e);
			startNext();
		}, Game::execute);
	}

	/** These listeners would only stop the frames and the music. */
	private static List<Object> unneeded(Object client, List<String> files, Set<Class<?>> changed) throws ReflectiveOperationException {
		List<Object> listeners = new ArrayList<>();
		if (!contain(files, SOUNDS)) listeners.add(invoke(client, "getSoundManager"));
		listeners.removeIf(listener -> changed.contains(listener.getClass()));
		return listeners;
	}

	/** The game prepares the terrain in advance and keeps particles for a while. If their code has changed, it can't draw what the old one has left. */
	public static void redraw(Set<Class<?>> changed) throws ReflectiveOperationException {
		List<String> names = changed.stream().map(Type::getInternalName).map(Names::toMojang).toList();
		if (names.stream().anyMatch(TERRAIN.asPredicate())) redrawTerrain();
		if (names.stream().anyMatch(name -> name.startsWith(PARTICLES))) invoke(get(Game.client(), "particleEngine"), "clearParticles");
	}

	private static void redrawTerrain() throws ReflectiveOperationException {
		invoke(get(Game.client(), "levelRenderer"), "allChanged");
	}

	/** The game does this for all items in the constructor of ItemRenderer. */
	private static void registerItemModels(Object client) throws ReflectiveOperationException {
		Object items = get(findClass("net/minecraft/core/registries/BuiltInRegistries"), "ITEM");
		Object renderer = invoke(client, "getItemRenderer"), models = invoke(renderer, "getItemModelShaper");
		Class<?> location = findClass("net/minecraft/client/resources/model/ModelResourceLocation");
		Set<?> withoutModel = (Set<?>) get(renderer.getClass(), "IGNORED");
		Map<?, ?> known = (Map<?, ?>) get(models, "shapes");
		for (Object item : (Iterable<?>) items) {
			if (withoutModel.contains(item) || known.containsKey(invoke(items, "getId", item))) continue;
			invoke(models, "register", item, invoke(location, "inventory", invoke(items, "getKey", item)));
		}
	}

	private static void report(String what, Throwable e) {
		System.out.println("[Injector] " + what + (e == null ? " are ready" : " are not loaded, press F3 + T"));
		if (e != null) e.printStackTrace();
	}
}
