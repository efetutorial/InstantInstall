package modinjector.game;

import java.lang.reflect.Field;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import static modinjector.Natives.deoptimizeReaders;
import static modinjector.Natives.setField;
import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.bytecode.ClassTools.readClass;
import static modinjector.bytecode.Redefinitions.classBytes;
import static modinjector.bytecode.Reflection.field;
import static modinjector.bytecode.Reflection.get;
import static modinjector.bytecode.Reflection.invoke;
import static modinjector.mixin.MixinConfigs.mixinsOf;

/** Rebuilds cached entity default attributes when mixins modify LivingEntity / subclass createAttributes factories. */
public final class EntityAttributes {

	private static final String LIVING_ENTITY = "net/minecraft/world/entity/LivingEntity";
	private static final String ENTITY_TYPE = "net/minecraft/world/entity/EntityType";
	private static final String DEFAULT_ATTRIBUTES = "net/minecraft/world/entity/ai/attributes/DefaultAttributes";
	private static final String ATTRIBUTE_BUILDER = "net/minecraft/world/entity/ai/attributes/AttributeSupplier$Builder";

	public static boolean needsRefresh(Collection<String> mods, Set<Class<?>> changed) {
		try {
			Class<?> living = findClass(LIVING_ENTITY);
			String builder = Type.getInternalName(findClass(ATTRIBUTE_BUILDER));
			for (Class<?> target : changed) {
				if (!living.isAssignableFrom(target)) continue;
				for (ClassNode mixin : mixinsOf(mods, Type.getInternalName(target))) {
					for (MethodNode m : mixin.methods) {
						if (usesBuilder(m, builder)) return true;
					}
				}
			}
		} catch (ClassNotFoundException ignored) {}
		return false;
	}

	private static boolean usesBuilder(MethodNode m, String builder) {
		if (m.desc.contains(builder) || m.signature != null && m.signature.contains(builder)) return true;
		for (AbstractInsnNode insn : m.instructions) {
			if (insn instanceof MethodInsnNode call && call.owner.equals(builder)) return true;
		}
		return false;
	}

	@SuppressWarnings("unchecked")
	public static void refresh() throws ReflectiveOperationException {
		Class<?> defaults = findClass(DEFAULT_ATTRIBUTES);
		String entityTypeDesc = Type.getDescriptor(findClass(ENTITY_TYPE));
		String builderReturn = "()" + Type.getDescriptor(findClass(ATTRIBUTE_BUILDER));
		ClassNode node = readClass(classBytes(defaults));
		MethodNode clinit = node.methods.stream().filter(m -> m.name.equals("<clinit>")).findFirst().orElse(null);
		if (clinit == null) return;

		Map<Object, Object> current = (Map<Object, Object>) get(defaults, "SUPPLIERS");
		Map<Object, Object> updated = new IdentityHashMap<>(current);
		Object entityType = null;
		for (AbstractInsnNode insn : clinit.instructions) {
			if (insn instanceof FieldInsnNode f && f.getOpcode() == Opcodes.GETSTATIC && f.desc.equals(entityTypeDesc)) {
				entityType = get(findClass(f.owner), f.name);
			} else if (entityType != null && insn instanceof MethodInsnNode call && call.getOpcode() == Opcodes.INVOKESTATIC && call.desc.equals(builderReturn)) {
				Object supplier = invoke(invoke(findClass(call.owner), call.name), "build");
				updated.put(entityType, supplier);
				entityType = null;
			}
		}
		try {
			current.putAll(updated);
		} catch (UnsupportedOperationException e) {
			Field suppliers = field(defaults, "SUPPLIERS");
			setField(suppliers, null, updated);
			deoptimizeReaders(new String[] {Type.getInternalName(defaults), suppliers.getName()});
		}
	}
}
