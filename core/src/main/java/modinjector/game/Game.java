package modinjector.game;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import modinjector.bytecode.ClassTools;

import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.bytecode.Reflection.invoke;

/** The running game. */
public final class Game {

	/** The render thread can be waiting for the injector itself, so it must not be waited for forever. */
	private static final int TIMEOUT_SECONDS = 10;

	/** Work for the render thread. The game would forget its own when the player leaves a world. */
	private static final Queue<Runnable> tasks = new ConcurrentLinkedQueue<>();

	public static Object client() throws ReflectiveOperationException {
		return invoke(findClass("net/minecraft/client/Minecraft"), "getInstance");
	}

	/** The client and everything that is made with it at the start and stays until the end, like the renderer, the HUD or the chat. */
	public static List<Object> parts() throws ReflectiveOperationException {
		Object client = client();
		List<Object> parts = new ArrayList<>(List.of(client));
		for (int i = 0; i < parts.size(); i++) { // parts of the parts are added on the way
			try {
				addParts(parts.get(i), client, parts);
			} catch (LinkageError e) {
				System.out.println("[Injector] " + parts.get(i).getClass().getName() + " needs a class that is not here: " + e.getMessage());
			}
		}
		return parts;
	}

	private static void addParts(Object owner, Object client, List<Object> parts) throws ReflectiveOperationException {
		for (Field field : owner.getClass().getDeclaredFields()) {
			if (Modifier.isStatic(field.getModifiers()) || !Modifier.isFinal(field.getModifiers()) || field.getType().isPrimitive()) continue;
			field.setAccessible(true);
			Object part = field.get(owner);
			if (part == null || parts.stream().anyMatch(known -> known == part)) continue;
			if (part.getClass().getClassLoader() != client.getClass().getClassLoader()) continue; // mods can't change classes of Java
			if (owner == client || needs(part.getClass(), client.getClass())) parts.add(part);
		}
	}

	/** Whether objects of the class are made for the client, others can be made for anything. */
	private static boolean needs(Class<?> part, Class<?> client) {
		return Arrays.stream(part.getDeclaredConstructors()).map(Constructor::getParameterTypes).anyMatch(types -> List.of(types).contains(client));
	}

	/** The running server, or null: also while it is still starting. */
	public static Object server() throws ReflectiveOperationException {
		Object server = invoke(client(), "getSingleplayerServer");
		return server != null && (boolean) invoke(server, "isReady") ? server : null;
	}

	/** Runs the task in the render thread before the next frame. */
	public static void execute(Runnable task) {
		tasks.add(task);
	}

	/** Called before every frame. */
	public static void runTasks() {
		for (Runnable task = tasks.poll(); task != null; task = tasks.poll()) task.run();
	}

	public interface Task {
		void run() throws Throwable;
	}

	/**
	 * Runs the task in the render thread between two frames and waits for it. Otherwise a mod could see only the beginning or only the end of a frame.
	 */
	public static void runBetweenFrames(Task task) throws Exception {
		FutureTask<?> future = new FutureTask<>(() -> {
			try {
				task.run();
			} catch (Throwable e) {
				throw ClassTools.<RuntimeException>sneaky(e);
			}
		}, null);
		if ((boolean) invoke(client(), "isSameThread")) future.run(); // a broken mod is turned off after its frame
		else execute(future);
		try {
			future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
		} finally {
			future.cancel(false); // too late, nothing may change after a failure
		}
	}

	public interface Action {
		void run() throws ReflectiveOperationException;
	}

	public static void attempt(Action action) {
		try {
			action.run();
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			System.out.println("[Injector] Part of the mod may not work until the world is opened again: " + e);
			e.printStackTrace();
		}
	}
}
