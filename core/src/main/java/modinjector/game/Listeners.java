package modinjector.game;

import java.lang.reflect.Array;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.IntStream;

import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.game.Game.field;
import static modinjector.game.Game.get;
import static modinjector.game.Game.invoke;

/** Fabric API can only add listeners of its events. */
public final class Listeners {

	private static final String EVENTS = "net/fabricmc/fabric/impl/base/event/EventFactoryImpl";

	public static void remove(Predicate<Object> isUnwanted) throws ReflectiveOperationException {
		for (Object event : Set.copyOf((Set<?>) get(findClass(EVENTS), "ARRAY_BACKED_EVENTS"))) {
			synchronized (get(event, "lock")) {
				remove(event, isUnwanted);
			}
		}
	}

	private static void remove(Object event, Predicate<Object> isUnwanted) throws ReflectiveOperationException {
		Object[] listeners = (Object[]) get(event, "handlers");
		int[] kept = IntStream.range(0, listeners.length).filter(i -> !isUnwanted.test(listeners[i])).toArray();
		if (kept.length == listeners.length) return;

		for (Object phase : (List<?>) get(event, "sortedPhases")) { // each one is a part of the array
			int start = (int) get(phase, "start"), end = start + (int) get(phase, "size");
			field(phase.getClass(), "start").set(phase, (int) IntStream.of(kept).filter(i -> i < start).count());
			field(phase.getClass(), "size").set(phase, (int) IntStream.of(kept).filter(i -> i >= start && i < end).count());
		}
		Object[] result = (Object[]) Array.newInstance(listeners.getClass().getComponentType(), kept.length);
		for (int i = 0; i < kept.length; i++) result[i] = listeners[kept[i]];
		field(event.getClass(), "handlers").set(event, result);
		invoke(event, "update");
	}
}
