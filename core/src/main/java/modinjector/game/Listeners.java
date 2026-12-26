package modinjector.game;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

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
		if (Arrays.stream((Object[]) get(event, "handlers")).noneMatch(isUnwanted)) return;
		int count = 0;
		for (Object phase : (List<?>) get(event, "sortedPhases")) {
			Object[] listeners = (Object[]) get(phase, "listeners");
			Object[] kept = Arrays.stream(listeners).filter(isUnwanted.negate()).toArray(size -> Arrays.copyOf(listeners, size)); // the type of the array stays
			field(phase.getClass(), "listeners").set(phase, kept);
			count += kept.length;
		}
		invoke(event, "rebuildInvoker", count);
	}
}
