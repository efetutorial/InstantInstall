package modinjector;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Remembers what the injector knows about mods, so that a mod that failed to load leaves nothing behind.
 * Collections created here take part in it on their own.
 */
public final class Rollback {

	private static final List<Map<?, ?>> maps = new CopyOnWriteArrayList<>();
	private static final List<Collection<?>> collections = new CopyOnWriteArrayList<>();
	/** What else has to be done if the mod that is loading now fails. */
	private static final List<Runnable> undo = new CopyOnWriteArrayList<>();

	public static void add(Runnable action) {
		undo.add(action);
	}

	public static <K, V> Map<K, V> map() {
		Map<K, V> map = new ConcurrentHashMap<>();
		maps.add(map);
		return map;
	}

	public static <T> Set<T> set() {
		Set<T> set = ConcurrentHashMap.newKeySet();
		collections.add(set);
		return set;
	}

	public static <T> List<T> list() {
		List<T> list = new CopyOnWriteArrayList<>();
		collections.add(list);
		return list;
	}

	/** The returned action restores everything as it is now, together with the given collections of Fabric Loader and Mixin. */
	static Runnable snapshot(List<Map<?, ?>> loaderMaps, List<Collection<?>> loaderCollections) {
		undo.clear();
		List<Runnable> actions = new ArrayList<>();
		List<Map<?, ?>> savedMaps = new ArrayList<>(maps);
		List<Collection<?>> savedCollections = new ArrayList<>(collections);
		for (Map<?, ?> map : savedMaps) actions.add(snapshot(map));
		for (Collection<?> collection : savedCollections) actions.add(snapshot(collection));
		for (Map<?, ?> map : loaderMaps) actions.add(snapshot(map));
		for (Collection<?> collection : loaderCollections) actions.add(snapshot(collection));
		return () -> {
			actions.forEach(Runnable::run);
			undo.forEach(Runnable::run);
			// classes that were used for the first time after the snapshot
			maps.stream().skip(savedMaps.size()).forEach(Map::clear);
			collections.stream().skip(savedCollections.size()).forEach(Collection::clear);
		};
	}

	@SuppressWarnings("unchecked")
	public static <K, V> Runnable snapshot(Map<K, V> map) {
		Map<K, V> copy = new HashMap<>(map);
		copy.replaceAll((key, value) -> value instanceof CopyOnWriteArrayList<?> list ? (V) new CopyOnWriteArrayList<>(list)
				: value instanceof ArrayList<?> list ? (V) new ArrayList<>(list) : value);
		return () -> {
			map.keySet().retainAll(copy.keySet());
			map.putAll(copy);
		};
	}

	public static <T> Runnable snapshot(Collection<T> collection) {
		List<T> copy = new ArrayList<>(collection);
		return () -> {
			collection.removeIf(item -> !copy.contains(item));
			if (List.copyOf(collection).equals(copy)) return; // the game may be reading it, so it must not be empty even for a moment
			collection.clear();
			collection.addAll(copy);
		};
	}
}
