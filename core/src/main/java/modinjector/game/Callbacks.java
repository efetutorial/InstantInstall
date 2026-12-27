package modinjector.game;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

import modinjector.mods.ModClasses;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.bytecode.ClassTools.readClass;
import static modinjector.bytecode.ClassTools.toByteArray;
import static modinjector.bytecode.Redefinitions.classBytes;
import static modinjector.bytecode.Redefinitions.redefineClass;
import static modinjector.bytecode.Reflection.get;
import static modinjector.bytecode.Reflection.invoke;

/** Fabric API calls listeners and draws parts of the HUD for all mods. Here its code learns to skip the mods that are off. */
public final class Callbacks {

	private static final String EVENT = "net/fabricmc/fabric/impl/base/event/ArrayBackedEvent";
	private static final String EVENTS = "net/fabricmc/fabric/impl/base/event/EventFactoryImpl";
	private static final String HUD_LAYER = "net/fabricmc/fabric/impl/client/rendering/hud/HudLayer$1"; // the only implementation

	private static final Set<String> off = ConcurrentHashMap.newKeySet();
	/** Mods that are off because of an error. */
	private static final Set<String> broken = ConcurrentHashMap.newKeySet();
	/** Layer of the HUD -> id of its mod, an empty string for parts of the game. They are drawn in every frame, and looking it up is slow. */
	private static final Map<Object, String> layers = new ConcurrentHashMap<>();
	private static boolean isPrepared;

	public static void turnOff(Collection<String> mods, boolean areBroken) throws ReflectiveOperationException {
		if (!isPrepared) prepare();
		isPrepared = true;
		off.addAll(mods);
		if (areBroken) broken.addAll(mods);
		update(mods);
	}

	public static boolean areOn(Collection<String> mods) {
		return Collections.disjoint(off, mods);
	}

	public static void turnOn(Collection<String> mods) throws ReflectiveOperationException {
		off.removeAll(mods);
		broken.removeAll(mods);
		update(mods);
	}

	/** Events of Fabric prepare the call of their listeners in advance. */
	private static void update(Collection<String> mods) throws ReflectiveOperationException {
		layers.clear(); // their mods may have been replaced
		for (Object event : Set.copyOf((Set<?>) get(findClass(EVENTS), "ARRAY_BACKED_EVENTS"))) {
			synchronized (get(event, "lock")) {
				Object[] listeners = (Object[]) get(event, "handlers");
				if (Arrays.stream(listeners).anyMatch(listener -> isFrom(mods, listener))) invoke(event, "update");
			}
		}
	}

	static boolean isFrom(Collection<String> mods, Object object) {
		String mod = ModClasses.owner(object.getClass());
		return mod != null && mods.contains(mod);
	}

	private static void prepare() {
		change(EVENT, Callbacks::filterListeners);
		change(HUD_LAYER, method -> {
			hideLayer(method);
			freeId(method);
		});
	}

	private static void change(String owner, Consumer<MethodNode> change) {
		Class<?> clazz;
		try {
			clazz = findClass(owner);
		} catch (ClassNotFoundException e) {
			return; // no such module of Fabric API
		}
		ClassNode node = readClass(classBytes(clazz));
		node.methods.forEach(change);
		redefineClass(clazz, toByteArray(node, false));
	}

	private static void filterListeners(MethodNode method) {
		List<FieldInsnNode> uses = new ArrayList<>();
		for (AbstractInsnNode insn : method.instructions) if (insn instanceof FieldInsnNode field && field.name.equals("handlers")) uses.add(field);
		if (uses.stream().anyMatch(insn -> insn.getOpcode() == Opcodes.PUTFIELD)) return; // the method adds listeners, it needs all of them
		for (FieldInsnNode read : uses) method.instructions.insert(read, call("active", "([Ljava/lang/Object;)[Ljava/lang/Object;"));
	}

	private static void hideLayer(MethodNode method) {
		if (!method.name.equals("isRemoved")) return;
		AbstractInsnNode end = Arrays.stream(method.instructions.toArray()).filter(insn -> insn.getOpcode() == Opcodes.IRETURN).findFirst().orElseThrow();
		method.instructions.insertBefore(end, new VarInsnNode(Opcodes.ALOAD, 0));
		method.instructions.insertBefore(end, call("isHidden", "(ZLjava/lang/Object;)Z"));
		method.maxStack++;
	}

	/** The id of a layer is free after its mod was replaced, the new version registers the same one. */
	private static void freeId(MethodNode method) {
		if (!method.name.equals("id")) return;
		AbstractInsnNode end = Arrays.stream(method.instructions.toArray()).filter(insn -> insn.getOpcode() == Opcodes.ARETURN).findFirst().orElseThrow();
		method.instructions.insertBefore(end, new VarInsnNode(Opcodes.ALOAD, 0));
		method.instructions.insertBefore(end, call("idOf", "(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"));
		method.instructions.insertBefore(end, new TypeInsnNode(Opcodes.CHECKCAST, Type.getReturnType(method.desc).getInternalName()));
		method.maxStack++;
	}

	private static MethodInsnNode call(String name, String desc) {
		return new MethodInsnNode(Opcodes.INVOKESTATIC, Type.getInternalName(Callbacks.class), name, desc, false);
	}

	/** Called by events: the listeners that they may call. The same array if it is all of them. */
	public static Object[] active(Object[] listeners) {
		Object[] active = Arrays.stream(listeners).filter(Callbacks::isActive).toArray(size -> Arrays.copyOf(listeners, size));
		return active.length == listeners.length ? listeners : active;
	}

	/** A mod that will be turned on again has to know where the player is, so it still gets the events that a late mod gets after loading. */
	private static boolean isActive(Object listener) {
		return !isFrom(off, listener) || !isFrom(broken, listener) && EventReplay.isReplayed(listener);
	}

	/** Called by layers of the HUD. */
	public static boolean isHidden(boolean isRemoved, Object layer) throws ReflectiveOperationException {
		if (isRemoved || off.isEmpty()) return isRemoved;
		if (!layers.containsKey(layer)) invoke(layer, "id"); // it remembers the owner
		return off.contains(layers.getOrDefault(layer, ""));
	}

	/** Called by layers of the HUD. */
	public static Object idOf(Object id, Object layer) throws ReflectiveOperationException {
		if (off.isEmpty()) return id;
		String mod = layers.get(layer);
		if (mod == null) layers.put(layer, mod = ownerOf(id, layer));
		return ModClasses.isFormer(mod) ? invoke(id, "withSuffix", "/replaced") : id;
	}

	private static String ownerOf(Object id, Object layer) throws ReflectiveOperationException {
		if (invoke(id, "getNamespace").equals("minecraft")) return "";
		Object element = invoke(layer, "element", (Object) null); // the argument is the original element, only parts of the game have it
		return Objects.requireNonNullElse(ModClasses.owner(element.getClass()), "");
	}
}
