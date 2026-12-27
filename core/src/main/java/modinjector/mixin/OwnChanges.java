package modinjector.mixin;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import org.objectweb.asm.tree.ClassNode;

import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.bytecode.ClassTools.readClass;
import static modinjector.bytecode.ClassTools.toByteArray;
import static modinjector.bytecode.Redefinitions.classBytes;
import static modinjector.bytecode.Redefinitions.redefineClass;

/** What the injector itself changes in the game and in Fabric API. */
public final class OwnChanges {

	private static final Map<Class<?>, Consumer<ClassNode>> changes = new ConcurrentHashMap<>();

	private OwnChanges() {}

	public static void add(String owner, Consumer<ClassNode> change) throws ClassNotFoundException {
		Class<?> clazz = findClass(owner);
		changes.put(clazz, change);
		redefineClass(clazz, toByteArray(repeat(clazz, readClass(classBytes(clazz))), false));
	}

	/** Mixins of mods are applied to the original class, so the change is needed again. */
	static ClassNode repeat(Class<?> clazz, ClassNode node) {
		changes.getOrDefault(clazz, unchanged -> {}).accept(node);
		return node;
	}
}
