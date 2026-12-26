package modinjector.game;

import java.util.List;

import modinjector.Environment;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

import static modinjector.Natives.setField;
import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.game.Game.field;
import static modinjector.game.Game.get;
import static modinjector.game.Game.invoke;

public final class KeyMappings {

	private static final String KEYS = "net/fabricmc/fabric/api/client/keybinding/v1/KeyBindingHelper";
	private static final String IMPLEMENTATION = "net/fabricmc/fabric/impl/client/keybinding/";

	public static void redirectKeys(ClassNode node) {
		for (MethodNode method : node.methods) {
			for (AbstractInsnNode insn : method.instructions.toArray()) {
				if (!(insn instanceof MethodInsnNode call) || !call.owner.equals(KEYS) || !call.name.equals("registerKeyBinding")) continue;
				method.instructions.insert(call, new TypeInsnNode(Opcodes.CHECKCAST, Type.getReturnType(call.desc).getInternalName()));
				String desc = "(Ljava/lang/Object;)Ljava/lang/Object;";
				String self = Type.getInternalName(KeyMappings.class);
				method.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, self, "registerKey", desc, false));
			}
		}
	}

	/** Fabric API accepts keys only before Options is created, so the key is added to the existing Options here. */
	public static Object registerKey(Object key) throws ReflectiveOperationException {
		synchronized (Environment.class) {
			Class<?> registry = findClass(IMPLEMENTATION + "KeyBindingRegistryImpl");
			@SuppressWarnings("unchecked")
			List<Object> known = (List<Object>) get(registry, "MODDED_KEY_BINDINGS");
			String name = (String) invoke(key, "getName");
			for (Object other : known) {
				if (!invoke(other, "getName").equals(name)) continue;
				throw new IllegalArgumentException("Attempted to register two key mappings with equal ID: " + name + "!");
			}
			known.add(key);
			Object options = get(Game.client(), "options");
			setField(field(options.getClass(), "keyMappings"), options, invoke(registry, "process", get(options, "keyMappings")));
			SavedKeys.add(name, key);
			return key;
		}
	}
}
