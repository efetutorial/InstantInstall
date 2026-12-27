package modinjector.game;

import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.bytecode.Reflection.invoke;

/** The running game. */
public final class Game {

	public static Object client() throws ReflectiveOperationException {
		return invoke(findClass("net/minecraft/client/Minecraft"), "getInstance");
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
