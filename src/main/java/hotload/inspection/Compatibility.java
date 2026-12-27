package hotload.inspection;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.ModDependency;
import net.fabricmc.loader.api.metadata.ModDependency.Kind;
import net.fabricmc.loader.api.metadata.ModMetadata;

/** Compares downloaded mods with each other and with the loaded ones, like Fabric does at startup. */
public final class Compatibility {

	/** A dependency that is not met. */
	public record Conflict(ModMetadata mod, ModDependency dependency) {

		public boolean isMissing() {
			return dependency.getKind() == Kind.DEPENDS;
		}
	}

	private Compatibility() {}

	/**
	 * Conflicts in the running game.
	 *
	 * @param updated - id of the loaded mod that will be replaced, the others stay as they are. null if there is none
	 */
	public static List<Conflict> now(List<ModFile> files, String updated) {
		List<ModMetadata> loaded = loaded().filter(mod -> !mod.getId().equals(updated)).toList();
		List<ModMetadata> added = files.stream().flatMap(ModFile::mods).filter(mod -> loaded.stream().noneMatch(other -> hasId(other, mod.getId()))).toList();
		return conflicts(added, Stream.concat(loaded.stream(), added.stream()).toList());
	}

	/** Conflicts that would not let the game start again. */
	public static List<Conflict> afterRestart(List<ModFile> files) {
		List<ModMetadata> added = files.stream().flatMap(ModFile::mods).toList();
		Stream<ModMetadata> kept = loaded().filter(mod -> files.stream().noneMatch(file -> file.id().equals(mod.getId())));
		return conflicts(added, Stream.concat(kept, added.stream()).toList());
	}

	/** Loaded mods outside of its jar that need this one. */
	public static List<Conflict> without(String id, Set<String> alreadyRemoved) {
		ModContainer removed = FabricLoader.getInstance().getModContainer(id).orElseThrow();
		return FabricLoader.getInstance().getAllMods().stream().filter(mod -> !isInside(mod, removed)).map(ModContainer::getMetadata)
				.filter(mod -> !alreadyRemoved.contains(mod.getId())).flatMap(mod -> mod.getDependencies().stream()
				.filter(dependency -> dependency.getKind() == Kind.DEPENDS && hasId(removed.getMetadata(), dependency.getModId()))
				.map(dependency -> new Conflict(mod, dependency))
		).toList();
	}

	private static boolean isInside(ModContainer mod, ModContainer jar) {
		return mod.getContainingMod().filter(parent -> parent == jar || isInside(parent, jar)).isPresent();
	}

	private static Stream<ModMetadata> loaded() {
		return FabricLoader.getInstance().getAllMods().stream().map(ModContainer::getMetadata);
	}

	/** What the added mods need and do not get, and what does not work together with them. */
	private static List<Conflict> conflicts(List<ModMetadata> added, List<ModMetadata> all) {
		return all.stream().flatMap(mod -> mod.getDependencies().stream()
				.filter(dependency -> switch (dependency.getKind()) {
					case DEPENDS -> !isMet(dependency, all) && (added.contains(mod) || added.stream().anyMatch(other -> hasId(other, dependency.getModId())));
					case BREAKS -> added.contains(mod) ? isMet(dependency, all) : isMet(dependency, added);
					default -> false; // only advice
				})
				.map(dependency -> new Conflict(mod, dependency))
		).toList();
	}

	private static boolean isMet(ModDependency dependency, List<ModMetadata> mods) {
		return mods.stream().anyMatch(mod -> hasId(mod, dependency.getModId()) && dependency.matches(mod.getVersion()));
	}

	static boolean hasId(ModMetadata mod, String id) {
		return mod.getId().equals(id) || mod.getProvides().contains(id);
	}
}
