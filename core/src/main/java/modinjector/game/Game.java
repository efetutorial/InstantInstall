package modinjector.game;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.bytecode.Reflection.invoke;

/** The running game. */
public final class Game {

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
