package instantinstall.install;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import com.google.common.collect.Multimap;
import modinjector.Environment;
import modinjector.bytecode.ClassTools;
import modinjector.bytecode.Redefinitions;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import static modinjector.bytecode.Reflection.get;
import static modinjector.bytecode.Reflection.invoke;

/** Mod Menu looks at the mods and their settings only when it starts, so it starts again after they change. */
public final class ModMenu {

	private static final Logger logger = LoggerFactory.getLogger("Instant Install");
	private static final Set<String> SKIPPED_CALLS = Set.of("register", "checkForUpdates"); // static, without arguments
	private static volatile boolean isOutdated;

	private ModMenu() {}

	/** Called when the running mods have changed. */
	static void expectRefresh() {
		isOutdated = true;
	}

	/** Called before a screen is shown, so that many changes need only one refresh. */
	public static void refresh() {
		if (!isOutdated || Redefinitions.isCollecting()) return; // a mod that is loading is not ready for it
		isOutdated = false;
		try {
			for (var mod : FabricLoader.getInstance().getEntrypointContainers("client", ClientModInitializer.class)) {
				if (mod.getProvider().getMetadata().getId().equals("modmenu")) restart(mod.getEntrypoint());
			}
		} catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
			logger.warn("Mod Menu shows new mods only after a restart", e);
		}
	}

	private static void restart(ClientModInitializer modMenu) throws ReflectiveOperationException {
		Class<?> type = modMenu.getClass();
		skipCalls(type);
		Map<?, ?> mods = (Map<?, ?>) get(type, "MODS"), roots = (Map<?, ?>) get(type, "ROOT_MODS");
		Multimap<?, ?> children = (Multimap<?, ?>) get(type, "PARENT_MAP");
		mods.clear();
		roots.clear();
		children.clear();
		((Map<?, ?>) get(type, "configScreenFactories")).clear();
		((Collection<?>) get(type, "apiImplementations")).clear();
		modMenu.onInitializeClient();

		List<?> off = NativeCore.off().map(mods::get).filter(Objects::nonNull).toList(); // Fabric still knows them
		mods.values().removeAll(off);
		roots.values().removeAll(off);
		children.values().removeAll(off);
		invoke(type, "clearModCountCache");
		invoke(type, "checkForUpdates");
	}

	/** Its button and key are there already, and the check for updates reads the list in the background, so it has to wait until the list is ready. */
	private static void skipCalls(Class<?> modMenu) {
		synchronized (Environment.class) {
			ClassNode node = ClassTools.readClass(Redefinitions.classBytes(modMenu));
			MethodNode start = node.methods.stream().filter(method -> method.name.equals("onInitializeClient")).findFirst().orElseThrow();
			boolean isChanged = false;
			for (AbstractInsnNode instruction : start.instructions.toArray()) {
				if (!(instruction instanceof MethodInsnNode call) || !SKIPPED_CALLS.contains(call.name)) continue;
				start.instructions.remove(call);
				isChanged = true;
			}
			if (isChanged) Redefinitions.redefineClass(modMenu, ClassTools.toByteArray(node, false));
		}
	}
}
