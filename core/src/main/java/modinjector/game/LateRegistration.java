package modinjector.game;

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
import static modinjector.game.Game.field;
import static modinjector.game.Game.get;
import static modinjector.game.Game.invoke;

/** Fabric API refuses to register keys after the game has started. Here it learns to add them to the running game. */
public final class LateRegistration {

	private static final String KEYS = "net/fabricmc/fabric/impl/client/keybinding/KeyBindingRegistryImpl";

	public static void allow() {
		allow(KEYS, "registerKeyBinding", "addKey");
	}

	/** @param action - a method of this class that gets the first argument of the registration */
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
		boolean isAllowed = false;
		for (AbstractInsnNode insn : method.instructions.toArray()) {
			if (insn.getOpcode() == Opcodes.ATHROW && !isAllowed) { // "too late" is the first check
				method.instructions.set(insn, new InsnNode(Opcodes.POP));
				isAllowed = true;
			} else if (insn.getOpcode() == Opcodes.ARETURN || insn.getOpcode() == Opcodes.RETURN) {
				method.instructions.insertBefore(insn, new VarInsnNode(Opcodes.ALOAD, 0));
				method.instructions.insertBefore(insn, new MethodInsnNode(Opcodes.INVOKESTATIC, Type.getInternalName(LateRegistration.class), action, "(Ljava/lang/Object;)V", false));
			}
		}
		method.maxStack++;
	}

	public static void addKey(Object key) throws ReflectiveOperationException {
		Object options = get(Game.client(), "options");
		setField(field(options.getClass(), "keyMappings"), options, invoke(findClass(KEYS), "process", get(options, "keyMappings")));
		SavedKeys.add((String) invoke(key, "getName"), key);
	}
}
