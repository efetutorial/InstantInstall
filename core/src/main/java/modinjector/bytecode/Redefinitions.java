package modinjector.bytecode;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import modinjector.Environment;
import modinjector.mods.ModClasses;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;

import static modinjector.Natives.loadedBytes;
import static modinjector.Natives.redefineClasses;

public final class Redefinitions {

	/** Each rebuild stops the game, so they are collected here while a mod is loading and applied with one call. */
	private static volatile Map<Class<?>, byte[]> pending;
	/** Static fields that get null together with the new versions of classes -> their setters. */
	private static final Map<Field, MethodHandle> cleared = new ConcurrentHashMap<>();

	/** From now on {@link #redefineClass} only remembers new versions of classes. */
	public static void collect() {
		pending = new LinkedHashMap<>();
	}

	/** What is collected now. */
	public static Map<Class<?>, byte[]> pending() {
		return new LinkedHashMap<>(pending);
	}

	public static boolean isCollecting() {
		return pending != null;
	}

	/** Whether the code runs because a mod is loading, and not because the game has called it meanwhile. */
	public static boolean isLoadingHere() {
		return isCollecting() && Thread.holdsLock(Environment.class);
	}

	public static void clearLater(Field field, MethodHandle setter) {
		cleared.put(field, setter);
	}

	/** Cancels {@link #clearLater}: the field has got another value. */
	public static void keep(Field field) {
		cleared.remove(field);
	}

	/** Drops everything collected that has not been applied. */
	public static void discard() {
		pending = null;
		cleared.clear();
	}

	public static byte[] classBytes(Class<?> clazz) {
		Map<Class<?>, byte[]> changes = pending;
		return changes != null && changes.containsKey(clazz) ? changes.get(clazz) : loadedBytes(clazz);
	}

	public static void redefineClass(Class<?> clazz, byte[] bytes) {
		Map<Class<?>, byte[]> changes = pending;
		if (changes != null) changes.put(clazz, bytes);
		else redefine(Collections.singletonMap(clazz, bytes));
	}

	/** Applies only new versions of classes of mods: the game does not use them yet, but the mods themselves will during initialization. */
	public static void applyToMods() {
		Map<Class<?>, byte[]> changes = new LinkedHashMap<>(pending);
		changes.keySet().removeIf(clazz -> !ModClasses.contains(Type.getInternalName(clazz)));
		if (changes.isEmpty()) return;
		redefine(changes);
		pending.keySet().removeAll(changes.keySet());
	}

	public static void applyRedefinitions() throws Throwable {
		Map<Class<?>, byte[]> changes = pending;
		if (!changes.isEmpty()) redefine(changes);
		for (MethodHandle setter : cleared.values()) setter.invoke((Object) null);
		pending = null;
	}

	/** The JVM looks for each constant of the new version in the old one. It is several times faster when they are in the same places. */
	private static byte[] keepConstants(Class<?> clazz, byte[] bytes) {
		ClassWriter writer = new ClassWriter(new ClassReader(loadedBytes(clazz)), 0);
		new ClassReader(bytes).accept(writer, 0);
		return writer.toByteArray();
	}

	private static void redefine(Map<Class<?>, byte[]> changes) {
		Class<?>[] classes = changes.keySet().toArray(new Class<?>[0]);
		byte[][] bytes = changes.entrySet().parallelStream().map(change -> keepConstants(change.getKey(), change.getValue())).toArray(byte[][]::new);
		redefineClasses(classes, bytes);
		for (Class<?> clazz : classes) System.out.println("[Injector] Redefined " + clazz.getName());
	}
}
