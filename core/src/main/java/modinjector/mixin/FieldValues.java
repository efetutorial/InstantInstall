package modinjector.mixin;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** A tiny map of names and values. The game creates thousands of objects with new fields in every frame, a real map would be too heavy for them. */
final class FieldValues {

	private static final Object[] NONE = {};

	/** Names and their values in turn. The array is never changed, only replaced. */
	private volatile Object[] entries = NONE;

	/** null - there is no such name. */
	Object get(String name) {
		Object[] current = entries;
		int index = indexOf(current, name);
		return index < 0 ? null : current[index + 1];
	}

	synchronized void put(String name, Object value) {
		int index = indexOf(entries, name);
		Object[] result = Arrays.copyOf(entries, index < 0 ? entries.length + 2 : entries.length);
		if (index < 0) index = entries.length;
		result[index] = name;
		result[index + 1] = value;
		entries = result;
	}

	/** Returns the value that was there before, null if there was none. */
	synchronized Object putIfAbsent(String name, Object value) {
		Object known = get(name);
		if (known == null) put(name, value);
		return known;
	}

	List<Object> all() {
		Object[] current = entries;
		List<Object> result = new ArrayList<>();
		for (int i = 1; i < current.length; i += 2) result.add(current[i]);
		return result;
	}

	/** Shallow copy of all stored field cells into target. */
	void copyTo(FieldValues target) {
		Object[] current = entries;
		for (int i = 0; i < current.length; i += 2) {
			Object value = current[i + 1];
			if (value != null && value.getClass().isArray()) {
				int length = Array.getLength(value);
				Object cell = Array.newInstance(value.getClass().getComponentType(), length);
				System.arraycopy(value, 0, cell, 0, length);
				value = cell;
			}
			target.put((String) current[i], value);
		}
	}

	private static int indexOf(Object[] entries, String name) {
		for (int i = 0; i < entries.length; i += 2) if (entries[i].equals(name)) return i;
		return -1;
	}
}
