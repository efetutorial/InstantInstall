package modinjector.game;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.impl.FabricLoaderImpl;

import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.bytecode.Reflection.invoke;

/** The running game. */
public final class Game {

	public static Object client() throws ReflectiveOperationException {
		if (FabricLoaderImpl.INSTANCE.getEnvironmentType() != EnvType.CLIENT) return null;
		return invoke(findClass("net/minecraft/client/Minecraft"), "getInstance");
	}

	/** The running server, or null: also while it is still starting. */
	public static Object server() throws ReflectiveOperationException {
		Object client = client(), server = client == null ? FabricLoaderImpl.INSTANCE.getGameInstance() : invoke(client, "getSingleplayerServer");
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
