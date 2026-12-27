package modinjector.bytecode;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import modinjector.Environment;
import modinjector.game.Game;
import modinjector.mods.ModClasses;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Type;

import static modinjector.Natives.loadedBytes;
import static modinjector.Natives.redefineClasses;

public final class Redefinitions {

	/** Tags of constants, see the JVM specification, 4.4. */
	private static final int CONSTANT_FLOAT = 4, CONSTANT_DOUBLE = 6;

	/** Each rebuild stops the game, so they are collected here while a mod is loading and applied with one call. */
	private static volatile Map<Class<?>, byte[]> pending;
	/** Static fields that get null together with the new versions of classes -> their setters. */
	private static final Map<Field, MethodHandle> cleared = new ConcurrentHashMap<>();

	private static final List<Game.Action> followers = new CopyOnWriteArrayList<>();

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
		followers.clear();
	}

	public static byte[] classBytes(Class<?> clazz) {
		Map<Class<?>, byte[]> changes = pending;
		return changes != null && changes.containsKey(clazz) ? changes.get(clazz) : loadedBytes(clazz);
	}

	public static void redefineClass(Class<?> clazz, byte[] bytes) {
		Map<Class<?>, byte[]> changes = pending;
		if (changes != null) changes.put(clazz, bytes);
		else prepare(Collections.singletonMap(clazz, bytes)).run();
	}

	/** Applies only new versions of classes of mods: the game does not use them yet, but the mods themselves will during initialization. */
	public static void applyToMods() {
		Map<Class<?>, byte[]> changes = new LinkedHashMap<>(pending);
		changes.keySet().removeIf(clazz -> !ModClasses.contains(Type.getInternalName(clazz)));
		prepare(changes).run();
		pending.keySet().removeAll(changes.keySet());
	}

	/** Applies everything while the game goes on, maybe in the middle of a frame. */
	public static void applyNow() {
		prepare(pending).run();
		pending = null;
	}

	/** The action has to run before the next frame, right after the classes have changed. */
	public static void runAfterChange(Game.Action action) {
		followers.add(action);
	}

	public static void applyRedefinitions() throws Exception {
		change(prepare(pending));
	}

	/** Changes the game between two frames. */
	public static void change(Runnable change) throws Exception {
		Game.runBetweenFrames(() -> {
			change.run();
			for (MethodHandle setter : cleared.values()) setter.invoke((Object) null);
			pending = null;
			followers.forEach(Game::attempt);
		});
	}

	/** The JVM looks for each constant of the new version in the old one. It is several times faster when they are in the same places. */
	private static byte[] keepConstants(Class<?> clazz, byte[] bytes) {
		ClassWriter writer = new ClassWriter(new ClassReader(withoutNaN(loadedBytes(clazz))), 0);
		new ClassReader(bytes).accept(writer, 0);
		return writer.toByteArray();
	}

	/** The JVM never finds NaN because it is not equal to itself, so all copies of it would be added again with every change. */
	private static byte[] withoutNaN(byte[] bytes) {
		ClassReader reader = new ClassReader(bytes);
		ByteBuffer constants = ByteBuffer.wrap(bytes);
		for (int i = 1; i < reader.getItemCount(); i++) {
			int value = reader.getItem(i);
			if (value == 0) continue; // the second half of the previous constant
			int tag = reader.readByte(value - 1);
			if (tag == CONSTANT_FLOAT && Float.isNaN(constants.getFloat(value))) constants.putFloat(value, 0);
			if (tag == CONSTANT_DOUBLE && Double.isNaN(constants.getDouble(value))) constants.putDouble(value, 0);
		}
		return bytes;
	}

	/** Everything slow happens here, the game stops only when the returned action runs. */
	private static Runnable prepare(Map<Class<?>, byte[]> changes) {
		Class<?>[] classes = changes.keySet().toArray(new Class<?>[0]);
		byte[][] bytes = changes.entrySet().parallelStream().map(change -> keepConstants(change.getKey(), change.getValue())).toArray(byte[][]::new);
		return () -> {
			if (classes.length > 0) redefineClasses(classes, bytes);
			for (Class<?> clazz : classes) System.out.println("[Injector] Redefined " + clazz.getName());
		};
	}
}
