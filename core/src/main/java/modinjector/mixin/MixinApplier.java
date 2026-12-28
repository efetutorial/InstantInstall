package modinjector.mixin;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import modinjector.Rollback;
import modinjector.bytecode.KnotClassWriter;
import modinjector.mods.ModClasses;
import modinjector.mods.TypeNames;
import modinjector.redirect.CodeRedirector.Target;
import modinjector.redirect.ReflectionPatcher;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.commons.SimpleRemapper;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;

import static modinjector.Environment.classLoader;
import static modinjector.bytecode.ClassTools.accessibleSuper;
import static modinjector.bytecode.ClassTools.bytesAfterMixins;
import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.bytecode.ClassTools.findTarget;
import static modinjector.bytecode.ClassTools.isAccessible;
import static modinjector.bytecode.ClassTools.loadClass;
import static modinjector.bytecode.ClassTools.newName;
import static modinjector.bytecode.ClassTools.readClass;
import static modinjector.bytecode.ClassTools.toByteArray;
import static modinjector.bytecode.CodeComparison.compareMethods;
import static modinjector.bytecode.CodeComparison.mixinOf;
import static modinjector.bytecode.CodeComparison.normalize;
import static modinjector.bytecode.Methods.cloneMethod;
import static modinjector.bytecode.Methods.declaration;
import static modinjector.bytecode.Methods.delegate;
import static modinjector.bytecode.Methods.toStatic;
import static modinjector.mods.TypeNames.isHidden;
import static modinjector.redirect.CodeRedirector.hideSelf;
import static modinjector.redirect.CodeRedirector.redirect;
import static modinjector.redirect.CodeRedirector.remap;
import static modinjector.redirect.GameRewriter.guardWrappers;

public final class MixinApplier {

	/** targetClass -> the generated class with moved methods. */
	private static final Map<String, Class<?>> handlers = Rollback.map();

	static Runnable snapshot() {
		return Rollback.snapshot(handlers);
	}

	/** The class with methods that mixins added to targetClass, null if there are none. */
	public static Class<?> handlersOf(String target) {
		return handlers.get(target);
	}

	/**
	 * RedefineClasses can't change the schema of a class, so everything added by our mixins
	 * (methods, fields, bodies of @Overwrite, the tail of the static block) is moved to a separate static class,
	 * and the schema of targetClass stays exactly as it was before them.
	 * Methods of other mixins that were created again under different names get their names from before.
	 *
	 * @param before - the class before our mixins
	 * @param after - the class after our mixins
	 * @return bytecode of after for redefine
	 */
	public static byte[] postApply(ClassNode before, ClassNode after) throws Exception {
		String handlersName = newName("StaticHandlers") + "_" + after.name.replace('/', '_');
		ClassNode external = new ClassNode(), holder = new ClassNode(); // code of new methods; declarations of new members for reflection
		external.visit(after.version, Opcodes.ACC_PUBLIC, handlersName, null, "java/lang/Object", null);
		external.sourceFile = after.sourceFile;
		holder.visit(after.version, Opcodes.ACC_PUBLIC | Opcodes.ACC_ABSTRACT, handlersName.replace("StaticHandlers_", "Members_"), null, "java/lang/Object", null);

		LateValues.extract(before, after, external);
		Map<String, String> modTypes = ModClasses.contains(after.name) ? modTypes(before) : null;
		SimpleRemapper modRemapper = modTypes == null ? null : new SimpleRemapper(modTypes);
		Set<String> moved = new HashSet<>();
		Map<String, String> renamed = moveMethods(before, after, external, holder, moved, modRemapper);
		Set<String> added = moveFields(before, after, holder, modRemapper);
		if (!holder.fields.isEmpty() || !holder.methods.isEmpty()) {
			ReflectionPatcher.addHolder(findTarget(after.name), loadClass(toByteArray(holder, true)));
		}
		restoreSchema(before, after);
		renameCalls(after, after.name, renamed);
		renameCalls(external, after.name, renamed);

		Set<String> original = new HashSet<>();
		for (MethodNode m : before.methods) original.add(m.name + m.desc);
		copyDefaults(after, external, original);
		if (!external.methods.isEmpty()) {
			Map<String, String> types = TypeNames.replacements();
			Target target = new Target(after.name, handlersName, moved, added);
			defineInnerClasses(external, target, types);
			handlers.put(after.name, defineStatics(external, target, types));
			redirect(after, target, Collections.emptySet(), types);
			Initializers.collect(after.name, handlers.get(after.name));
			LateValues.run(findTarget(after.name), handlers.get(after.name));
		}

		if (modTypes != null) after = patchModTarget(before, after, modTypes); // a mixin into a mod
		return toByteArray(after, true);
	}

	/** Erased types that were already erased when the mod class was loaded. */
	private static Map<String, String> modTypes(ClassNode before) {
		Map<String, String> types = TypeNames.replacements();
		if (!TypeNames.isRenamed(before.superName)) types.remove(before.superName);
		types.keySet().removeIf(name -> mentionsInSchema(before, "L" + name + ";"));
		return types;
	}

	private static boolean mentionsInSchema(ClassNode node, String desc) {
		return node.fields.stream().anyMatch(field -> field.desc.contains(desc))
				|| node.methods.stream().anyMatch(method -> method.desc.contains(desc));
	}

	private static ClassNode patchModTarget(ClassNode before, ClassNode after, Map<String, String> types) {
		redirect(after, null, Collections.emptySet(), types);
		guardWrappers(after);
		after.innerClasses.removeIf(inner -> types.containsKey(inner.name)
				|| inner.outerName != null && isHidden(inner.outerName, types) && (!ModClasses.contains(inner.outerName) || ModClasses.isMixin(inner.outerName)));
		if (types.isEmpty()) return after;
		if (isHidden(after.name, types)) { // the interface stays itself, but objects of this type are Object in its code too
			String name = after.name;
			after = hideSelf(after);
			types.put(after.name, name);
		}
		ClassNode remapped = remap(after, types);
		restoreSchema(before, remapped);
		return remapped;
	}

	/** Leaves in after only the methods of before. Fills moved with name + desc of the others, returns new names -> names from before. */
	private static Map<String, String> moveMethods(ClassNode before, ClassNode after, ClassNode external, ClassNode holder, Set<String> moved, SimpleRemapper remapper) {
		if (remapper != null) {
			Set<String> signatures = new HashSet<>(); // Object replaces an erased type, so a method may match its own bridge
			for (MethodNode m : after.methods) if ((m.access & Opcodes.ACC_BRIDGE) == 0) signatures.add(m.name + remapper.mapMethodDesc(m.desc));
			after.methods.removeIf(m -> (m.access & Opcodes.ACC_BRIDGE) != 0 && !signatures.add(m.name + remapper.mapMethodDesc(m.desc)));
		}
		Map<String, MethodNode> original = new HashMap<>(), missing = new LinkedHashMap<>(); // missing - not present in after
		for (MethodNode m : before.methods) {
			original.put(m.name + m.desc, m);
			missing.put(m.name + m.desc, m);
		}
		for (MethodNode m : after.methods) missing.remove(m.name + (remapper == null ? m.desc : remapper.mapMethodDesc(m.desc)));

		Map<String, String> renamed = new HashMap<>();
		for (MethodNode mn : new ArrayList<>(after.methods)) {
			String key = mn.name + (remapper == null ? mn.desc : remapper.mapMethodDesc(mn.desc));
			MethodNode old = original.get(key);
			MethodNode applied = mn.name.equals("<clinit>") ? Initializers.remember(after.name, mn) : null;
			if (mn.name.equals("<init>")) Initializers.extract(before, mn, external);

			if (old == null && (old = findSame(mn, missing.values())) != null) {
				missing.remove(old.name + old.desc);
				renamed.put(mn.name, old.name);
				mn.name = old.name;
			} else if (mn.name.equals("<clinit>")) {
				MethodNode tail = Initializers.tail(before, applied == null ? old : applied, mn);
				if (tail != null) external.methods.add(tail);
				if (old == null) after.methods.remove(mn);
				else if (tail != null || applied != null) after.methods.set(after.methods.indexOf(mn), old);
			} else if (old == null) {
				after.methods.remove(mn);
				if ((mn.access & Opcodes.ACC_SYNTHETIC) == 0) holder.methods.add(declaration(mn));
				if ((mn.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0) {
					moved.add(mn.name + mn.desc);
					external.methods.add(toStatic(after.name, mn));
				}
			} else if (isOurs(mn) && !isOurs(old) && (mn.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) == 0) { // @Overwrite
				MethodNode body = toStatic(after.name, mn);
				external.methods.add(body);
				after.methods.set(after.methods.indexOf(mn),
						(old.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE)) != 0 ? old : delegate(old, external.name, body.desc));
			}
			if (old != null) mn.access = old.access;
		}
		Set<Class<?>> target = Set.of(findTarget(after.name));
		for (MethodNode old : missing.values()) { // their mixin is gone
			after.methods.add(MixinHooks.isOverride(old, target) ? MixinHooks.callParent(old, after.superName) : old);
		}
		return renamed;
	}

	/** Leaves in after only the fields of before, returns name + desc of the others. */
	private static Set<String> moveFields(ClassNode before, ClassNode after, ClassNode holder, SimpleRemapper remapper) {
		Set<String> old = new HashSet<>(), added = new HashSet<>();
		for (FieldNode f : before.fields) old.add(f.name + f.desc);
		for (FieldNode f : after.fields) {
			if (old.contains(f.name + (remapper == null ? f.desc : remapper.mapDesc(f.desc)))) continue;
			added.add(f.name + f.desc);
			holder.fields.add(f);
			AddedFields.add(after.name, f);
		}
		return added;
	}

	/** The JVM rejects a new version of a class where any of this is different. */
	private static void restoreSchema(ClassNode before, ClassNode after) {
		after.fields = before.fields;
		after.interfaces = before.interfaces;
		after.nestHostClass = before.nestHostClass;
		after.nestMembers = before.nestMembers;
		after.permittedSubclasses = before.permittedSubclasses;
		after.recordComponents = before.recordComponents;
		after.access = before.access;
	}

	/** Changes names of methods of owner in calls and method references. */
	private static void renameCalls(ClassNode node, String owner, Map<String, String> names) {
		for (MethodNode method : node.methods) {
			for (AbstractInsnNode insn : method.instructions) {
				if (insn instanceof MethodInsnNode call && call.owner.equals(owner)) call.name = names.getOrDefault(call.name, call.name);
				if (!(insn instanceof InvokeDynamicInsnNode indy)) continue;
				indy.bsmArgs = indy.bsmArgs.clone(); // the array is shared with copies of the method
				for (int i = 0; i < indy.bsmArgs.length; i++) {
					if (!(indy.bsmArgs[i] instanceof Handle handle) || !handle.getOwner().equals(owner)) continue;
					String name = names.getOrDefault(handle.getName(), handle.getName());
					indy.bsmArgs[i] = new Handle(handle.getTag(), owner, name, handle.getDesc(), handle.isInterface());
				}
			}
		}
	}

	/** The class whose name an instruction contains, an empty string if there is none. */
	private static String mentionedClass(AbstractInsnNode insn) {
		if (insn instanceof TypeInsnNode type) return type.desc;
		if (insn instanceof MethodInsnNode call) return call.owner;
		if (insn instanceof FieldInsnNode field) return field.owner;
		return "";
	}

	/** Mixin puts inner classes of mixins in the package of targetClass, but the mixin code has moved to another one. They become public here. */
	private static void defineInnerClasses(ClassNode external, Target target, Map<String, String> types) throws Exception {
		Pattern generated = Pattern.compile(Pattern.quote(target.name()) + "\\$.+\\$[0-9a-f]{32}"); // Mixin ends the names with a UUID, 32 hex digits
		Set<String> known = new HashSet<>();
		Deque<ClassNode> queue = new ArrayDeque<>(Collections.singleton(external));
		List<byte[]> result = new ArrayList<>();
		while (!queue.isEmpty()) {
			for (MethodNode method : queue.poll().methods) {
				for (AbstractInsnNode insn : method.instructions) {
					String name = mentionedClass(insn);
					if (!generated.matcher(name).matches() || !known.add(name)) continue;
					ClassNode inner = readClass(bytesAfterMixins(name.replace('/', '.')));
					queue.add(inner);
					redirect(inner, target, Collections.emptySet(), types);
					int hidden = Opcodes.ACC_PRIVATE | Opcodes.ACC_PROTECTED;
					inner.access |= Opcodes.ACC_PUBLIC;
					for (MethodNode m : inner.methods) if (!m.name.equals("<clinit>")) m.access = m.access & ~hidden | Opcodes.ACC_PUBLIC;
					for (FieldNode f : inner.fields) f.access = f.access & ~hidden | Opcodes.ACC_PUBLIC;
					inner.nestHostClass = null;
					ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
					inner.accept(new ClassRemapper(cw, new SimpleRemapper(types)));
					result.add(cw.toByteArray());
				}
			}
		}
		for (byte[] inner : result) loadClass(inner);
	}

	/**
	 * Loads a class with static methods that act on behalf of target.
	 * Parents of target and classes of its package that are inaccessible from outside get into types too.
	 */
	public static Class<?> defineStatics(ClassNode external, Target target, Map<String, String> types) throws Exception {
		String owner = target.name();
		Set<String> hierarchy = new HashSet<>();
		hierarchy.add(owner);
		for (Class<?> c : findClass(owner).getNestMembers()) hierarchy.add(Type.getInternalName(c)); // they share private members
		for (Class<?> c = findClass(owner); c != null && c.getClassLoader() == classLoader; c = c.getSuperclass()) {
			hierarchy.add(Type.getInternalName(c));
			if (!isAccessible(c)) types.put(Type.getInternalName(c), accessibleSuper(c));
		}
		for (String name : classesIn(external, owner.substring(0, owner.lastIndexOf('/') + 1))) {
			hierarchy.add(name); // generated handlers live in another package and lose package-private and protected access
			if (!isAccessible(findClass(name))) types.put(name, accessibleSuper(findClass(name)));
		}

		redirect(external, target, hierarchy, types);
		guardWrappers(external);
		ClassNode remapped = new ClassNode();
		external.accept(new ClassRemapper(remapped, new SimpleRemapper(types)));
		Set<String> signatures = new HashSet<>(); // Object replaces an erased type, so a method may match its own bridge
		for (MethodNode m : remapped.methods) if ((m.access & Opcodes.ACC_BRIDGE) == 0) signatures.add(m.name + m.desc);
		remapped.methods.removeIf(m -> (m.access & Opcodes.ACC_BRIDGE) != 0 && !signatures.add(m.name + m.desc));
		for (MethodNode m : remapped.methods) m.access &= ~Opcodes.ACC_BRIDGE;
		ClassWriter cw = new KnotClassWriter(ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);
		remapped.accept(cw);

		Class<?> result = loadClass(cw.toByteArray());
		System.out.println("[Injector] Loaded generated class " + external.name + " for " + owner);
		return result;
	}

	/** Classes of the package that the code mentions. */
	private static Set<String> classesIn(ClassNode code, String folder) {
		Set<String> found = new HashSet<>();
		code.accept(new ClassRemapper(new ClassNode(), new Remapper(Opcodes.ASM9) {
			@Override
			public String map(String name) {
				if (name.startsWith(folder) && name.indexOf('/', folder.length()) < 0) found.add(name);
				return name;
			}
		}));
		return found;
	}

	/** default methods of added interfaces that targetClass itself does not implement. */
	private static void copyDefaults(ClassNode target, ClassNode external, Set<String> existing) {
		Set<String> present = new HashSet<>(existing);
		for (MethodNode m : external.methods) present.add(m.name + m.desc.replace("(L" + target.name + ";", "("));

		for (String itf : AddedInterfaces.of(target.name)) {
			ClassNode node = ModClasses.get(itf);
			if (node == null) continue;
			for (MethodNode m : node.methods) {
				if ((m.access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_STATIC)) == 0 && present.add(m.name + m.desc)) {
					external.methods.add(toStatic(target.name, m));
				}
			}
		}
	}

	private static MethodNode findSame(MethodNode method, Collection<MethodNode> candidates) {
		MethodNode normalized = cloneMethod(method);
		normalize(normalized);
		for (MethodNode candidate : candidates) {
			MethodNode other = cloneMethod(candidate);
			normalize(other);
			if (method.desc.equals(candidate.desc) && compareMethods(normalized, other)) return candidate;
		}
		return null;
	}

	/** The method came from one of our mixins. */
	static boolean isOurs(MethodNode method) {
		String mixin = mixinOf(method);
		return mixin != null && ModClasses.isMixin(mixin.replace('.', '/'));
	}
}
