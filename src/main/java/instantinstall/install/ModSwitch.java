package instantinstall.install;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import instantinstall.inspection.Compatibility;
import instantinstall.inspection.Compatibility.Conflict;
import instantinstall.inspection.ModFile;
import instantinstall.inspection.Support;
import instantinstall.install.Installer.State;
import modinjector.mods.ModClasses;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModDependency.Kind;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;

/** Turns mods off and on together with the mods that need them or that they need. Works in a background thread. */
final class ModSwitch {

	/** What worlds and objects in them consist of. */
	private static final List<Registry<?>> WORLD_CONTENT = List.of(
			BuiltInRegistries.BLOCK, BuiltInRegistries.ITEM, BuiltInRegistries.ENTITY_TYPE, BuiltInRegistries.BLOCK_ENTITY_TYPE,
			BuiltInRegistries.ATTRIBUTE, BuiltInRegistries.DATA_COMPONENT_TYPE
	);

	/** A mod that Fabric does not find in the folder -> the one that downloads and starts it. */
	private static final Map<String, String> STARTERS = Map.of("essential", "essential-container");

	/** Ids of the mods that are off or will be after a restart. */
	private static final Set<String> leaving = ConcurrentHashMap.newKeySet();

	/** Ids of mods that can go off together. Large jars take half a second to inspect. */
	private static final Set<Set<String>> switchable = ConcurrentHashMap.newKeySet();

	/**
	 * What has to be done to turn a mod off.
	 *
	 * @param needs  - who needs the mod
	 * @param jars   - ids of the mod and of all that can't work without it
	 * @param ids    - the same with the mods inside of their jars
	 * @param isLive - whether the running game can go on without them
	 */
	record Plan(List<Conflict> needs, Set<String> jars, Set<String> ids, boolean isLive) {

		/** Instant Install can't work without itself and what it needs. */
		boolean isPossible() {
			return !jars.contains("instant-install");
		}

		Stream<ModMetadata> dependents() {
			return needs.stream().map(Conflict::mod);
		}
	}

	private ModSwitch() {}

	static Plan plan(String id) throws IOException {
		if (!FabricLoader.getInstance().isModLoaded(id)) return new Plan(List.of(), Set.of(id), Set.of(id), false);
		Set<String> jars = reach(List.of(id), jar -> Compatibility.without(jar, leaving).stream().map(conflict -> jarOf(conflict.mod().getId())));
		Set<String> ids = idsIn(jars);
		while (ids.removeIf(nested -> !jars.contains(nested) && isShared(nested, ids))) {} // it may need another one
		return new Plan(Compatibility.without(id, leaving), jars, ids, areSwitchable(jars, ids) && !haveWorldContent(ids));
	}

	/** Whether a mod inside of a jar serves the others too. Nobody mentions modules of Fabric API. */
	private static boolean isShared(String id, Set<String> ids) {
		return id.startsWith("fabric-") || Compatibility.without(id, leaving).stream().anyMatch(conflict -> !ids.contains(conflict.mod().getId()));
	}

	private static boolean areSwitchable(Set<String> jars, Set<String> ids) throws IOException {
		if (switchable.contains(ids)) return true;
		Map<String, Path> files = ModsFolder.byId(ModsFolder.jars());
		for (String jar : jars) if (files.containsKey(jar) && !ModsFolder.read(files.get(jar)).isSwitchable(ids)) return false;
		switchable.add(ids);
		return true;
	}

	private static boolean haveWorldContent(Set<String> ids) {
		return WORLD_CONTENT.stream().flatMap(registry -> registry.keySet().stream()).anyMatch(entry -> ids.contains(entry.getNamespace()));
	}

	/** The files stay, but Fabric does not load them anymore. */
	static void turnOff(Plan plan) throws IOException {
		leave(plan);
		ModsFolder.disable(plan.jars());
	}

	static void remove(Plan plan, String id) throws IOException {
		leave(plan);
		ModsFolder.remove(id);
	}

	/** Replaces a mod with its new version, the last one of the files. If the game has to be restarted for it, returns AFTER_RESTART. */
	static State update(List<ModFile> files) throws IOException {
		turnOn(Installer.neededBy(files));
		Plan old = plan(files.getLast().id());
		boolean isLive = canReplace(old, files) && NativeCore.load(files, old.ids());
		switchable.clear();
		ModsFolder.save(files);
		return isLive ? State.UP_TO_DATE : State.AFTER_RESTART;
	}

	/** Mods that need the old version have links to its classes, so they can't get the new one. */
	private static boolean canReplace(Plan old, List<ModFile> files) {
		boolean isSupported = files.stream().allMatch(file -> file.support() == Support.ANY_TIME && file.isSwitchable(old.ids()));
		return isSupported && old.isLive() && old.needs().isEmpty() && fitNow(files, old.ids());
	}

	/** Whether the files can be loaded next to the running mods. Code of a new mod would not find renamed classes. */
	static boolean fitNow(List<ModFile> files, Set<String> replaced) {
		return Compatibility.now(files, replaced).isEmpty() && Installer.neededBy(files).stream().noneMatch(ModClasses::isRenamed);
	}

	/** Conflicts of the files with the other mods that Fabric will find at the next start. Loaded mods that they need are turned on. */
	static List<Conflict> afterRestart(List<ModFile> files) throws IOException {
		Set<String> needed = withNeeds(Installer.neededBy(files)).stream().map(ModSwitch::jarOf).collect(Collectors.toSet());
		Map<String, Path> jars = ModsFolder.byId(ModsFolder.disabledJars());
		jars.keySet().retainAll(needed);
		jars.putAll(ModsFolder.byId(ModsFolder.jars()));
		files.forEach(file -> jars.remove(file.id()));

		List<ModMetadata> added = files.stream().flatMap(ModFile::mods).toList();
		List<ModMetadata> all = new ArrayList<>(added);
		for (String id : jars.keySet()) all.addAll(contents(id, jars.get(id)));
		Set<String> found = files.stream().map(ModFile::id).collect(Collectors.toSet());
		found.addAll(jars.keySet());
		outside(found).forEach(all::add);
		return Compatibility.conflicts(added, all);
	}

	/** Whether the game can find the loaded mod again after a restart. */
	static boolean isSaved(String id) throws IOException {
		return Stream.concat(ModsFolder.jars().stream(), ModsFolder.disabledJars().stream()).anyMatch(jar -> jarOf(id).equals(ModsFolder.idOf(jar)))
				|| outside(Set.of()).anyMatch(mod -> mod.getId().equals(id));
	}

	private static void leave(Plan plan) {
		if (plan.isLive()) NativeCore.switchMods(plan.ids(), Set.of());
		leaving.addAll(plan.ids());
	}

	/** Turns on loaded mods and everything they need, if it is off. */
	static void turnOn(Collection<String> mods) throws IOException {
		Set<String> all = reach(mods, mod -> contents(jarOf(mod)).flatMap(ModSwitch::needs));
		Set<String> jars = all.stream().map(ModSwitch::jarOf).collect(Collectors.toSet());
		Set<String> ids = idsIn(jars);
		switchMods(Set.of(), ids);
		ModsFolder.enable(jars);
	}

	/** Changes only the running game, both at the same moment. */
	static void switchMods(Set<String> off, Set<String> on) {
		NativeCore.switchMods(off, on);
		leaving.removeAll(on);
		leaving.addAll(off);
	}

	/** Loaded mods that are not from the jars and will be there after a restart, like the game itself. */
	static Stream<ModMetadata> outside(Set<String> jars) {
		return FabricLoader.getInstance().getAllMods().stream().map(ModContainer::getMetadata).filter(mod -> {
			String jar = jarOf(mod.getId());
			return !jars.contains(jar) && !leaving.contains(jar) && !NativeCore.isRunning(jar);
		});
	}

	/** The loaded mods and all that they need. */
	static Set<String> withNeeds(Collection<String> mods) {
		return reach(mods, id -> needs(container(id).getMetadata()));
	}

	/** Loaded mods that this one needs. */
	static Stream<String> needs(ModMetadata mod) {
		return mod.getDependencies().stream().filter(dependency -> dependency.getKind() == Kind.DEPENDS)
				.flatMap(dependency -> FabricLoader.getInstance().getModContainer(dependency.getModId()).stream())
				.map(container -> container.getMetadata().getId()); // the dependency may be another name of the mod
	}

	/** The mods and everything that next leads to, step by step. */
	private static Set<String> reach(Collection<String> mods, Function<String, Stream<String>> next) {
		Set<String> found = new LinkedHashSet<>(mods);
		Deque<String> queue = new ArrayDeque<>(mods);
		while (!queue.isEmpty()) next.apply(queue.poll()).filter(found::add).forEach(queue::add);
		return found;
	}

	private static ModContainer container(String id) {
		return FabricLoader.getInstance().getModContainer(id).orElseThrow();
	}

	/** Id of the mod whose jar contains this one. */
	static String jarOf(String id) {
		return FabricLoader.getInstance().getModContainer(id).flatMap(ModContainer::getContainingMod).map(parent -> jarOf(parent.getMetadata().getId()))
				.orElse(STARTERS.getOrDefault(id, id));
	}

	static Set<String> idsIn(Set<String> jars) {
		return jars.stream().flatMap(ModSwitch::contents).map(ModMetadata::getId).collect(Collectors.toSet());
	}

	/** The mods in the jar. The game may have loaded another version of it. */
	static List<ModMetadata> contents(String id, Path jar) throws IOException {
		boolean isLoaded = FabricLoader.getInstance().isModLoaded(id) && container(id).getMetadata().getVersion().equals(ModsFolder.metadata(jar).getVersion());
		return isLoaded ? contents(id).toList() : ModsFolder.read(jar).mods().toList();
	}

	/** The mod and everything inside of its jar or started by it. */
	private static Stream<ModMetadata> contents(String id) {
		Stream<String> nested = container(id).getContainedMods().stream().map(mod -> mod.getMetadata().getId());
		Stream<String> started = STARTERS.keySet().stream().filter(mod -> STARTERS.get(mod).equals(id) && FabricLoader.getInstance().isModLoaded(mod));
		return Stream.concat(Stream.of(container(id).getMetadata()), Stream.concat(nested, started).flatMap(ModSwitch::contents));
	}
}
