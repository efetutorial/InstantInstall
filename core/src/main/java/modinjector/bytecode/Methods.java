package modinjector.bytecode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.UnaryOperator;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodNode;

/** Makes new methods from the existing ones. */
public final class Methods {

	/** A copy of the method as public static, where this is the first argument. */
	public static MethodNode toStatic(String owner, MethodNode method) {
		MethodNode copy = cloneMethod(method);
		if ((method.access & Opcodes.ACC_STATIC) == 0) copy.desc = withSelf(owner, method.desc);
		copy.access = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | (method.access & Opcodes.ACC_BRIDGE);
		copy.signature = null;
		copy.visibleAnnotations = copy.invisibleAnnotations = null;
		copy.visibleParameterAnnotations = copy.invisibleParameterAnnotations = null;
		return copy;
	}

	/** The same method without a body. */
	public static MethodNode declaration(MethodNode method) {
		MethodNode copy = cloneMethod(method);
		copy.instructions.clear();
		copy.tryCatchBlocks.clear();
		copy.localVariables = null;
		copy.visibleLocalVariableAnnotations = copy.invisibleLocalVariableAnnotations = null;
		if ((copy.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0) {
			copy.instructions.add(new InsnNode(Opcodes.ACONST_NULL));
			copy.instructions.add(new InsnNode(Opcodes.ATHROW));
		}
		return copy;
	}

	/** A method with the signature of original that only calls the static owner.name + desc. */
	public static MethodNode delegate(MethodNode original, String owner, String desc) {
		MethodNode stub = new MethodNode(original.access, original.name,
				original.desc, original.signature, original.exceptions.toArray(new String[0]));
		stub.visibleAnnotations = original.visibleAnnotations;
		loadArguments(stub, desc);
		stub.visitMethodInsn(Opcodes.INVOKESTATIC, owner, original.name, desc, false);
		stub.visitInsn(Type.getReturnType(desc).getOpcode(Opcodes.IRETURN));
		return stub;
	}

	public static void loadArguments(MethodNode method, String desc) {
		loadArguments(method, desc, 0);
	}

	/** @param local - number of the first argument among local variables */
	public static void loadArguments(MethodNode method, String desc, int local) {
		for (Type argument : Type.getArgumentTypes(desc)) {
			method.visitVarInsn(argument.getOpcode(Opcodes.ILOAD), local);
			local += argument.getSize();
		}
	}

	/** Descriptor of a static method that gets the object as its first argument. */
	public static String withSelf(String owner, String desc) {
		return "(L" + owner + ";" + desc.substring(1);
	}

	public static MethodNode cloneMethod(MethodNode node) {
		MethodNode copy = new MethodNode(node.access, node.name, node.desc, node.signature, node.exceptions.toArray(new String[0]));
		node.accept(copy);
		return copy;
	}

	/** Instructions without labels, line numbers and frames. */
	public static List<AbstractInsnNode> code(MethodNode method) {
		List<AbstractInsnNode> result = new ArrayList<>();
		for (AbstractInsnNode insn : method.instructions) if (insn.getOpcode() >= 0) result.add(insn);
		return result;
	}

	/** Removes bridge methods whose signature collides with another method after type erasure. */
	public static void removeDuplicateBridges(ClassNode node, UnaryOperator<String> mapDesc) {
		Set<String> signatures = new HashSet<>();
		for (MethodNode m : node.methods) if ((m.access & Opcodes.ACC_BRIDGE) == 0) signatures.add(m.name + mapDesc.apply(m.desc));
		node.methods.removeIf(m -> (m.access & Opcodes.ACC_BRIDGE) != 0 && !signatures.add(m.name + mapDesc.apply(m.desc)));
	}
}
