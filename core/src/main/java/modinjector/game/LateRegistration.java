package modinjector.game;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import modinjector.Rollback;
import modinjector.mixin.OwnChanges;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import static modinjector.Natives.deoptimizeReaders;
import static modinjector.Natives.setField;
import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.bytecode.Redefinitions.isCollecting;
import static modinjector.bytecode.Redefinitions.runAfterChange;
import static modinjector.bytecode.Reflection.create;
import static modinjector.bytecode.Reflection.field;
import static modinjector.bytecode.Reflection.get;
import static modinjector.bytecode.Reflection.invoke;
import static modinjector.game.Game.attempt;

/** Fabric API refuses to register some things after the game has started or when their names are taken. Here it learns to do it. */
public final class LateRegistration {

	private static final String KEYS = "net/fabricmc/fabric/impl/client/keybinding/KeyBindingRegistryImpl";
	private static final String KEY = "net/minecraft/client/KeyMapping";
	private static final String PICTURES = "net/fabricmc/fabric/impl/client/rendering/SpecialGuiElementRegistryImpl";

	public static void allow() throws ClassNotFoundException {
		allow(KEYS, "registerKeyBinding", "addKey");
		allow(PICTURES, "register", "addPicture");
		allow(KEY + "$Category", "register", null);
		allow("net/fabricmc/fabric/impl/client/rendering/hud/HudElementRegistryImpl", "lambda$validateUnique$5", null);
	}

	/** Mods create keys in another thread while the game goes through all of them. */
	public static void shareKeys() throws ReflectiveOperationException {
		Class<?> key = findClass(KEY);
		Field all = field(key, "ALL");
		setField(all, null, new ConcurrentHashMap<>((Map<?, ?>) all.get(null)));
		deoptimizeReaders(new String[] {Type.getInternalName(key), all.getName()});
	}

	/** @param action - a method of this class that gets the first argument of the registration, null if there is nothing to do */
	private static void allow(String owner, String registration, String action) throws ClassNotFoundException {
		OwnChanges.add(owner, node -> {
			if (node.methods.stream().noneMatch(method -> Names.toMojang(method.name).equals(registration))) System.out.println("[Injector] No " + registration + " in " + owner);
			for (MethodNode method : node.methods) if (Names.toMojang(method.name).equals(registration)) allow(method, action);
		});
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
		Object options = get(Game.client(), "options");
		Object[] keys = (Object[]) get(options, "keyMappings");
		String name = (String) invoke(key, "getName");
		for (int i = 0; i < keys.length; i++) {
			if (keys[i] == key || !invoke(keys[i], "getName").equals(name)) continue;
			Object old = keys[i]; // of the previous version of the mod
			keys[i] = key;
			((List<?>) get(findClass(KEYS), "MODDED_KEY_BINDINGS")).remove(old);
			invoke(key, "setKey", get(old, "key"));
		}
		setField(field(options.getClass(), "keyMappings"), options, invoke(findClass(KEYS), "process", (Object) keys));
		if (!isCollecting()) updateButtons(); // otherwise the mod may still be creating keys
	}

	/** Called before a mod adds its keys. If it fails, they disappear. A key replaces the old one with its name already when it is created. */
	public static void rememberKeys() throws ReflectiveOperationException {
		Object options = get(Game.client(), "options"), keys = ((Object[]) get(options, "keyMappings")).clone();
		Rollback.add(Rollback.snapshot((Map<?, ?>) get(findClass(KEY), "ALL")));
		Rollback.add(Rollback.snapshot((List<?>) get(findClass(KEYS), "MODDED_KEY_BINDINGS")));
		runAfterChange(() -> invoke(findClass(KEY), "resetMapping"));
		Rollback.add(() -> attempt(() -> {
			setField(field(options.getClass(), "keyMappings"), options, keys);
			updateButtons();
		}));
	}

	/** The game looks for a key by its button in a map, which only the main thread can change. */
	private static void updateButtons() throws ReflectiveOperationException {
		Game.execute(() -> attempt(() -> invoke(findClass(KEY), "resetMapping")));
	}

	public static void addPicture(Object factory) throws ReflectiveOperationException {
		Object client = Game.client();
		Game.execute(() -> attempt(() -> addPicture(factory, client))); // only the render thread may create renderers
	}

	@SuppressWarnings("unchecked")
	private static void addPicture(Object factory, Object client) throws ReflectiveOperationException {
		Object screenRenderer = get(get(client, "gameRenderer"), "guiRenderer");
		Object context = create(findClass(PICTURES + "$ContextImpl"), client, get(screenRenderer, "bufferSource"), get(screenRenderer, "submitNodeCollector"));
		Object renderer = invoke(factory, "createSpecialRenderer", context);
		Object state = invoke(renderer, "getRenderStateClass");
		((Map<Object, Object>) get(screenRenderer, "pictureInPictureRenderers")).put(state, renderer);
		((Map<Object, Object>) get(findClass(PICTURES), "REGISTERED_FACTORIES")).put(state, factory);
	}
}
