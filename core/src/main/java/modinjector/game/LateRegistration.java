package modinjector.game;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

import modinjector.Rollback;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import static modinjector.Natives.setField;
import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.bytecode.ClassTools.readClass;
import static modinjector.bytecode.ClassTools.toByteArray;
import static modinjector.bytecode.Redefinitions.classBytes;
import static modinjector.bytecode.Redefinitions.redefineClass;
import static modinjector.bytecode.Reflection.create;
import static modinjector.bytecode.Reflection.field;
import static modinjector.bytecode.Reflection.get;
import static modinjector.bytecode.Reflection.invoke;
import static modinjector.game.Game.attempt;

/** Fabric API refuses to register some things after the game has started or under a name that is taken. Here it learns to add them to the running game. */
public final class LateRegistration {

	private static final String KEYS = "net/fabricmc/fabric/impl/client/keymapping/KeyMappingRegistryImpl";
	private static final String KEY = "net/minecraft/client/KeyMapping";
	private static final String HUD = "net/fabricmc/fabric/impl/client/rendering/hud/HudElementRegistryImpl";
	private static final String PICTURES = "net/fabricmc/fabric/impl/client/rendering/PictureInPictureRendererRegistryImpl";

	public static void allow() {
		allow(KEYS, "registerKeyMapping", "addKey");
		allow(PICTURES, "register", "addPicture");
		allow(KEY + "$Category", "register", null);
		allow(HUD, "lambda$validateUnique$0", null);
	}

	/** @param action - a method of this class that gets the first argument of the registration, null if there is nothing to do */
	private static void allow(String owner, String registration, String action) {
		Class<?> registry;
		try {
			registry = findClass(owner);
		} catch (ClassNotFoundException e) {
			return; // no such module of Fabric API
		}
		ClassNode node = readClass(classBytes(registry));
		for (MethodNode method : node.methods) if (method.name.equals(registration)) allow(method, action);
		redefineClass(registry, toByteArray(node, false));
	}

	private static void allow(MethodNode method, String action) {
		for (AbstractInsnNode insn : method.instructions.toArray()) {
			if (insn.getOpcode() == Opcodes.ATHROW) { // "too late" or "already registered"
				method.instructions.set(insn, new InsnNode(Opcodes.POP));
			} else if (action != null && (insn.getOpcode() == Opcodes.ARETURN || insn.getOpcode() == Opcodes.RETURN)) {
				method.instructions.insertBefore(insn, new VarInsnNode(Opcodes.ALOAD, 0));
				method.instructions.insertBefore(insn, new MethodInsnNode(Opcodes.INVOKESTATIC, Type.getInternalName(LateRegistration.class), action, "(Ljava/lang/Object;)V", false));
			}
		}
		method.maxStack++;
	}

	public static void addKey(Object key) throws ReflectiveOperationException {
		Object options = get(Game.client(), "options"), old = null;
		Object[] keys = (Object[]) get(options, "keyMappings");
		String name = (String) invoke(key, "getName");
		for (Object other : keys) if (other != key && invoke(other, "getName").equals(name)) old = other;
		if (old != null) keys = without(old, keys);
		setField(field(options.getClass(), "keyMappings"), options, invoke(findClass(KEYS), "process", (Object) keys));
		SavedKeys.add(name, key, old);
	}

	/** A new version of a mod registers its keys again instead of the old ones. */
	private static Object[] without(Object old, Object[] keys) throws ReflectiveOperationException {
		registeredKeys().remove(old);
		return Arrays.stream(keys).filter(key -> key != old).toArray(size -> Arrays.copyOf(keys, size));
	}

	@SuppressWarnings("unchecked")
	private static List<Object> registeredKeys() throws ReflectiveOperationException {
		return (List<Object>) get(findClass(KEYS), "MODDED_KEY_BINDINGS");
	}

	/** If the mod fails, its keys disappear. A key replaces the old one with its name already when it is created. */
	public static void rememberKeys() throws ReflectiveOperationException {
		if (Game.client() == null) return;
		Object options = get(Game.client(), "options"), keys = get(options, "keyMappings");
		Rollback.add(Rollback.snapshot((Map<?, ?>) get(findClass(KEY), "ALL")));
		Rollback.add(Rollback.snapshot(registeredKeys()));
		Rollback.add(() -> attempt(() -> {
			setField(field(options.getClass(), "keyMappings"), options, keys);
			invoke(findClass(KEY), "resetMapping");
		}));
	}

	public static void addPicture(Object factory) throws ReflectiveOperationException {
		Object client = Game.client();
		((Executor) client).execute(() -> attempt(() -> addPicture(factory, client))); // only the render thread may create renderers
	}

	@SuppressWarnings("unchecked")
	private static void addPicture(Object factory, Object client) throws ReflectiveOperationException {
		Object renderer = invoke(factory, "createRenderer", create(findClass(PICTURES + "$ContextImpl"), client));
		Object state = invoke(renderer, "getRenderStateClass");
		((Map<Object, Object>) get(get(get(client, "gameRenderer"), "guiRenderer"), "pictureInPictureRenderers")).put(state, renderer);
		((Map<Object, Object>) get(findClass(PICTURES), "REGISTERED_FACTORIES")).put(state, factory);
	}
}
