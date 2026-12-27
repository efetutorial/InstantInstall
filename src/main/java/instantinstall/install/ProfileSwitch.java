package instantinstall.install;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import instantinstall.inspection.Compatibility;
import instantinstall.inspection.Compatibility.Conflict;
import instantinstall.inspection.ModFile;
import instantinstall.inspection.Support;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModDependency;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** The way from the mods that are on to those of a profile. Nothing changes before {@link #run}. Works in a background thread. */
final class ProfileSwitch {

	private static final String OWN_ID = "instant-install";

	/** All jars of the folder by ids of their mods. */
	private final Map<String, Path> jars = ModsFolder.byId(ModsFolder.disabledJars());
	/** What is in the jars, the main mod is the first. */
	private final Map<String, List<ModMetadata>> contents = new HashMap<>();
	private final Set<String> on;
	private final Set<String> selected;
	/** Mods of the profile that are missing or can't work. */
	private final Set<String> skipped;
	private final Map<String, ModSwitch.Plan> leaving = new HashMap<>();
	/** Selected mods that are new for this game and that it can load now. */
	private final List<ModFile> loading;

	ProfileSwitch(Set<String> profile) throws IOException {
		Map<String, Path> enabled = ModsFolder.byId(ModsFolder.jars());
		on = enabled.keySet();
		jars.putAll(enabled);
		for (String id : jars.keySet()) contents.put(id, ModSwitch.contents(id, jars.get(id)));

		skipped = new TreeSet<>(without(profile, jars.keySet()));
		selected = without(profile, skipped);
		if (on.contains(OWN_ID)) selected.add(OWN_ID); // it needs Fabric API and Mod Menu, so they stay too
		for (List<Conflict> conflicts = conflicts(); !conflicts.isEmpty(); conflicts = conflicts()) resolve(conflicts.getFirst());
		if (skipped.contains(OWN_ID)) throw new IllegalStateException("Instant Install can't work with these mods");

		for (String id : without(on, selected)) leaving.put(id, ModSwitch.plan(id));
		loading = loadable();
	}

	/** What would not let Fabric start the game. It ignores mods inside of jars that don't fit, so only the main ones count. */
	private List<Conflict> conflicts() {
		List<ModMetadata> main = selected.stream().map(id -> contents.get(id).getFirst()).toList();
		Stream<ModMetadata> all = Stream.concat(ModSwitch.outside(jars.keySet()), selected.stream().map(contents::get).flatMap(List::stream));
		return Compatibility.conflicts(main, all.toList()).stream().filter(conflict -> main.contains(conflict.mod())).toList();
	}

	/** Adds what the mod needs or gives up the mod. */
	private void resolve(Conflict conflict) {
		Optional<String> needed = conflict.isMissing() ? jarWith(conflict.dependency()) : Optional.empty();
		if (needed.isPresent()) {
			selected.add(needed.get());
			return;
		}
		selected.remove(conflict.mod().getId());
		skipped.add(conflict.mod().getId());
	}

	/** Prefers the needed mod itself to jars that only contain it. */
	private Optional<String> jarWith(ModDependency dependency) {
		return without(without(jars.keySet(), selected), skipped).stream().filter(id -> Compatibility.isMet(dependency, contents.get(id)))
				.max(Comparator.comparing(dependency.getModId()::equals));
	}

	private List<ModFile> loadable() throws IOException {
		List<ModFile> files = new ArrayList<>();
		for (String id : without(selected, on)) if (!isLoaded(id)) files.add(ModsFolder.read(jars.get(id)));
		files.removeIf(file -> file.support() != Support.ANY_TIME);
		List<ModFile> fitting = new ArrayList<>();
		while (files.removeIf(file -> addIfFits(file, fitting))) {} // a mod fits only after the ones that it needs
		return fitting;
	}

	private static boolean addIfFits(ModFile file, List<ModFile> others) {
		others.add(file);
		if (ModSwitch.fitNow(others, Set.of())) return true;
		others.removeLast();
		return false;
	}

	/** What happens to which mods, the most important first. Empty if nothing changes. */
	Component changes() {
		Set<String> now = loading.stream().map(ModFile::id).collect(Collectors.toSet());
		selected.stream().filter(ProfileSwitch::isLoaded).forEach(now::add);
		MutableComponent changes = Component.empty();
		addLine(changes, "skipped", skipped);
		addLine(changes, "off_later", leaving(false));
		addLine(changes, "on_later", without(without(selected, on), now));
		addLine(changes, "off", leaving(true));
		addLine(changes, "on", without(now, on));
		return changes;
	}

	private void addLine(MutableComponent changes, String change, Collection<String> ids) {
		if (ids.isEmpty()) return;
		String names = ids.stream().map(id -> contents.containsKey(id) ? contents.get(id).getFirst().getName() : id).sorted().collect(Collectors.joining(", "));
		changes.append(Component.translatable("instant-install.switch." + change, names)).append("\n");
	}

	void run() throws IOException {
		Set<String> staying = Stream.concat(selected.stream(), leaving(false).stream()).filter(ProfileSwitch::isLoaded).collect(Collectors.toSet());
		Set<String> running = ModSwitch.idsIn(staying);
		running.addAll(Installer.neededBy(loading));
		running = ModSwitch.withNeeds(running);
		Set<String> off = leaving(true).stream().flatMap(id -> leaving.get(id).ids().stream()).collect(Collectors.toSet());
		ModSwitch.switchMods(without(off, running), running);
		for (String id : leaving(false)) ModSwitch.turnOff(leaving.get(id));
		ModsFolder.disable(leaving(true));
		ModsFolder.enable(without(selected, on));
		if (!loading.isEmpty() && !NativeCore.load(loading)) throw new IllegalStateException("The new mods were not loaded");
	}

	private Set<String> leaving(boolean isLive) {
		return leaving.keySet().stream().filter(id -> leaving.get(id).isLive() == isLive).collect(Collectors.toSet());
	}

	private static boolean isLoaded(String id) {
		return FabricLoader.getInstance().isModLoaded(id);
	}

	private static Set<String> without(Set<String> ids, Set<String> excluded) {
		return ids.stream().filter(id -> !excluded.contains(id)).collect(Collectors.toSet());
	}
}
