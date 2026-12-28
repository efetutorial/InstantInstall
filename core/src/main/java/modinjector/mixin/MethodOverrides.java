package modinjector.mixin;

import java.lang.invoke.CallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.MutableCallSite;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import modinjector.Rollback;
import modinjector.mods.ModClasses;
import modinjector.mods.TypeNames;
import modinjector.redirect.CodeRedirector.Target;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

import static modinjector.Environment.classLoader;
import static modinjector.Environment.trusted;
import static modinjector.Natives.patchVirtual;
import static modinjector.bytecode.ClassTools.declaredMethods;
import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.bytecode.ClassTools.loadClass;
import static modinjector.bytecode.ClassTools.newName;
import static modinjector.bytecode.ClassTools.readClass;
import static modinjector.bytecode.ClassTools.supertypes;
import static modinjector.bytecode.ClassTools.toByteArray;
import static modinjector.bytecode.Methods.loadArguments;
import static modinjector.bytecode.Methods.toStatic;
import static modinjector.bytecode.Methods.withSelf;
import static modinjector.bytecode.Redefinitions.classBytes;
import static modinjector.bytecode.Redefinitions.redefineClass;
import static modinjector.mixin.MixinApplier.defineStatics;
import static modinjector.mixin.MixinApplier.handlersOf;
import static modinjector.redirect.CodeRedirector.dynamicCall;
import static modinjector.redirect.Linker.findStatic;

public final class MethodOverrides {

	/** name + desc of JDK methods overridden by mixins -> name. */
	private static final Map<String, String> virtualOverrides = Rollback.map();
	/** child.name + desc -> the call of the newest override. The method tables of the class are changed only for the first one. */
	private static final Map<String, MutableCallSite> virtualCalls = new ConcurrentHashMap<>();
	private static final String LINK_VIRTUAL_DESC = MethodType.methodType(CallSite.class, MethodHandles.Lookup.class, String.class, MethodType.class, String.class)
			.toMethodDescriptorString();
	/** owner.name + desc -> the class with the original body of a method that has got a jump to an override. */
	private static final Map<String, Class<?>> originals = Rollback.map();
	/** Class of a mod -> its code without jumps. The game can be built again from the original classes, but these are prepared for the injector. */
	private static final Map<Class<?>, byte[]> cleanModClasses = Rollback.map();
	/** Overrides of methods that can't be overridden normally. */
	private static final List<ForcedOverride> forcedOverrides = Rollback.list();
	private static final String OVERRIDE = "$override";

	/** A class of the mod (child) overrides a method of a game class (owner). */
	private static final class ForcedOverride {

		final String owner, name, desc, child;
		boolean isApplied;

		ForcedOverride(String owner, String name, String desc, String child) {
			this.owner = owner;
			this.name = name;
			this.desc = desc;
			this.child = child;
		}
	}

	/** The JVM checks super calls of such methods without knowing about the override. */
	public static boolean overridesJdk(String name, String desc) {
		return virtualOverrides.containsKey(name + desc);
	}

	public static Set<String> overriddenJdkNames() {
		return new HashSet<>(virtualOverrides.values());
	}

	public static boolean hasForced() {
		return !forcedOverrides.isEmpty();
	}

	static Runnable snapshot() {
		Runnable jumps = Rollback.snapshot(originals);
		Map<MutableCallSite, MethodHandle> targets = new HashMap<>();
		for (MutableCallSite call : virtualCalls.values()) targets.put(call, call.getTarget());
		return () -> {
			jumps.run();
			targets.forEach(MutableCallSite::setTarget);
		};
	}

	/** Called before target is rebuilt: its methods lose the jumps. */
	public static void forgetOriginals(Class<?> target) {
		String prefix = Type.getInternalName(target) + ".";
		originals.keySet().removeIf(method -> method.startsWith(prefix));
	}

	/** The class of a mod before it got jumps, null if it has none. */
	static byte[] withoutJumps(Class<?> clazz) {
		return cleanModClasses.get(clazz);
	}

	/** Whether methods of the class jump to overrides that mixins added to its subclasses. */
	public static boolean hasJumps(Class<?> parent) {
		String prefix = Type.getInternalName(parent) + ".";
		return originals.keySet().stream().anyMatch(method -> method.startsWith(prefix));
	}

	/** A new method of a loaded class does not get into the vtable, so the jump to it is placed in the method of the parent. */
	public static void overrideInherited(Class<?> target) throws Exception {
		Class<?> handler = handlersOf(Type.getInternalName(target));
		if (handler == null) return;

		String owner = Type.getInternalName(target);
		for (Method m : handler.getMethods()) {
			if (m.getDeclaringClass() != handler || m.getParameterCount() == 0 || !m.getParameterTypes()[0].isAssignableFrom(target)) continue;
			if (findDeclared(target, m) != null) continue; // @Overwrite
			String desc = Type.getMethodDescriptor(m);
			for (Class<?> parent : supertypes(target, new LinkedHashSet<>())) {
				Method inherited = parent == target ? null : findDeclared(parent, m);
				if (inherited == null) continue;

				String original = Type.getMethodDescriptor(inherited);
				if (parent.getClassLoader() != classLoader) {
					overrideVirtual(parent, m.getName(), original, owner, MethodHandles.lookup().unreflect(m));
					break;
				}
				String type = withSelf(Type.getInternalName(parent), original);
				override(parent, m.getName(), original, owner,
						dynamicCall(type, Opcodes.INVOKESTATIC, Type.getInternalName(handler), m.getName(), desc, owner));
				break;
			}
		}
	}

	private static Method findDeclared(Class<?> parent, Method handler) {
		Class<?>[] args = Arrays.copyOfRange(handler.getParameterTypes(), 1, handler.getParameterCount());
		for (Method m : declaredMethods(parent)) {
			if (m.getName().equals(handler.getName()) && Arrays.equals(m.getParameterTypes(), args) && m.getReturnType() == handler.getReturnType()
					&& !Modifier.isStatic(m.getModifiers()) && !Modifier.isPrivate(m.getModifiers())) return m;
		}
		return null;
	}

	/** Adds to the beginning of parent.name: if (this instanceof child) return call(this, args). */
	private static void override(Class<?> parent, String name, String desc, String child, InvokeDynamicInsnNode call) throws Exception {
		String owner = Type.getInternalName(parent);
		byte[] bytes = classBytes(parent);
		if (ModClasses.contains(owner)) cleanModClasses.putIfAbsent(parent, bytes);
		ClassNode node = readClass(bytes);
		for (MethodNode m : node.methods) {
			if (!m.name.equals(name) || !m.desc.equals(desc) || m.instructions.size() == 0) continue;

			String key = owner + "." + name + desc;
			if (!originals.containsKey(key)) originals.put(key, copyOriginal(node, m));

			MethodNode prologue = new MethodNode();
			LabelNode skip = new LabelNode();
			prologue.instructions.add(new VarInsnNode(Opcodes.ALOAD, 0));
			prologue.instructions.add(dynamicCall("(Ljava/lang/Object;)Z", Opcodes.INSTANCEOF, child, "", "", child));
			prologue.instructions.add(new JumpInsnNode(Opcodes.IFEQ, skip));
			loadArguments(prologue, call.desc);
			prologue.instructions.add(call);
			prologue.instructions.add(new InsnNode(Type.getReturnType(desc).getOpcode(Opcodes.IRETURN)));
			prologue.instructions.add(skip);
			m.instructions.insert(prologue.instructions);

			redefineClass(parent, toByteArray(node, true));
			System.out.println("[Injector] Override " + owner + "." + name + desc + " in " + child);
		}
	}

	/** Loads a class where the method is static, to call it when owner itself has got a jump instead. */
	private static Class<?> copyOriginal(ClassNode owner, MethodNode method) throws Exception {
		ClassNode external = new ClassNode();
		String name = newName("Original");
		external.visit(owner.version, Opcodes.ACC_PUBLIC, name, null, "java/lang/Object", null);
		external.methods.add(toStatic(owner.name, method));
		Target target = new Target(owner.name, name, Collections.emptySet(), Collections.emptySet());
		return defineStatics(external, target, new HashMap<>());
	}

	/**
	 * JDK methods must not be changed: the whole JVM calls them, and hashCode is also native. Instead, a default method of a
	 * generated interface is placed in the method tables of targetClass and its subclasses, as the JVM does with default methods.
	 */
	private static void overrideVirtual(Class<?> parent, String name, String desc, String child, MethodHandle handler) throws Exception {
		String type = withSelf("java/lang/Object", desc), key = child + "." + name + desc;
		MethodHandle target = handler.asType(MethodType.fromMethodDescriptorString(type, classLoader));
		MutableCallSite known = virtualCalls.putIfAbsent(key, new MutableCallSite(target));
		if (known != null) {
			known.setTarget(target);
			virtualOverrides.put(name + desc, name);
			return;
		}

		ClassNode node = new ClassNode();
		String holderName = newName("Virtual");
		node.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT, holderName, null, "java/lang/Object", null);
		MethodNode body = new MethodNode(Opcodes.ACC_PUBLIC, name, desc, null, null);
		loadArguments(body, type);
		Handle bootstrap = new Handle(Opcodes.H_INVOKESTATIC, Type.getInternalName(MethodOverrides.class), "linkVirtual", LINK_VIRTUAL_DESC, false);
		body.visitInvokeDynamicInsn(name, type, bootstrap, key);
		body.visitInsn(Type.getReturnType(desc).getOpcode(Opcodes.IRETURN));
		node.methods.add(body);
		Class<?> holder = loadClass(toByteArray(node, true));
		Class.forName(holder.getName(), true, classLoader);

		Method original = null;
		for (Method m : parent.getDeclaredMethods()) if (m.getName().equals(name) && Type.getMethodDescriptor(m).equals(desc)) original = m;
		boolean done = patchVirtual(findClass(child), parent, original, holder, holder.getDeclaredMethods()[0]);
		if (done) {
			virtualOverrides.put(name + desc, name);
			redefineClass(parent, classBytes(parent)); // drops the code where the JIT has already inlined the old method
		} else {
			virtualCalls.remove(key);
		}
		System.out.println("[Injector] " + (done ? "Override " : "This JVM can't override ") + parent.getName() + "." + name + desc + " in " + child);
	}

	/** Bootstrap for {@link #overrideVirtual}. */
	public static CallSite linkVirtual(MethodHandles.Lookup lookup, String name, MethodType type, String key) {
		return virtualCalls.get(key);
	}

	/** A super call that knows about methods the classes do not really have. null - call it the usual way. */
	public static MethodHandle linkSuper(MethodHandles.Lookup lookup, Class<?> owner, String name, String desc, MethodType method) throws Throwable {
		Class<?> caller = lookup.lookupClass();
		if (owner == caller) return null; // private
		if (owner == Object.class && name.equals("clone") && desc.equals("()Ljava/lang/Object;") && AddedInterfaces.isWrapped("java/lang/Cloneable")) {
			return MethodHandles.lookup().findStatic(MethodOverrides.class, "cloneObject", MethodType.methodType(Object.class, Object.class));
		}

		for (Class<?> c : owner.isInterface() ? Collections.<Class<?>>singleton(owner) : supertypes(caller.getSuperclass(), new LinkedHashSet<>())) {
			String type = Type.getInternalName(c);
			MethodHandle added = findStatic(handlersOf(type), name, desc.substring(1), false);
			if (added != null) return added;
			if (declares(c, name + OVERRIDE, method)) return lookup.findSpecial(c, name + OVERRIDE, method, caller);
			Class<?> copied = originals.get(type + "." + name + desc);
			if (copied != null) return findStatic(copied, name, desc.substring(1), false);
			if (declares(c, name, method)) return null;
		}
		return null;
	}

	/** Shallow copy of an object whose class gained Cloneable from a mixin and cannot use Object.clone. */
	private static Object cloneObject(Object self) throws Throwable {
		boolean isCloneable = self instanceof Cloneable;
		if (!isCloneable) {
			for (String target : AddedInterfaces.wrappedTargets("java/lang/Cloneable")) {
				if (findClass(target).isInstance(self)) {
					isCloneable = true;
					break;
				}
			}
		}
		if (!isCloneable) throw new CloneNotSupportedException(self.getClass().getName());

		Object copy = Cloner.copy(self);
		if (copy instanceof FieldCarrier carrier) carrier.injector$setValues(null);
		FieldStorage.copyValues(self, copy);
		return copy;
	}

	/** Cached Unsafe handles for shallow-copying objects in {@link #cloneObject}, loaded only if needed. */
	private static final class Cloner {

		private static final MethodHandle ALLOCATE, GET_FIELDS, GET_OFFSET;
		private static final Map<Class<?>, MethodHandle[]> ACCESSORS = new HashMap<>();

		static {
			try {
				Class<?> unsafeClass = Class.forName("jdk.internal.misc.Unsafe");
				Object unsafe = trusted.findStatic(unsafeClass, "getUnsafe", MethodType.methodType(unsafeClass)).invoke();
				ALLOCATE = trusted.findVirtual(unsafeClass, "allocateInstance", MethodType.methodType(Object.class, Class.class)).bindTo(unsafe);
				GET_FIELDS = trusted.findVirtual(Class.class, "getDeclaredFields0", MethodType.methodType(Field[].class, boolean.class));
				GET_OFFSET = trusted.findVirtual(unsafeClass, "objectFieldOffset", MethodType.methodType(long.class, Field.class)).bindTo(unsafe);
				for (Class<?> type : new Class<?>[] {boolean.class, byte.class, short.class, char.class, int.class, long.class, float.class, double.class, Object.class}) {
					String kind = type.isPrimitive() ? Character.toUpperCase(type.getName().charAt(0)) + type.getName().substring(1) : "Reference";
					MethodHandle getter = trusted.findVirtual(unsafeClass, "get" + kind, MethodType.methodType(type, Object.class, long.class)).bindTo(unsafe);
					MethodHandle setter = trusted.findVirtual(unsafeClass, "put" + kind, MethodType.methodType(void.class, Object.class, long.class, type)).bindTo(unsafe);
					ACCESSORS.put(type, new MethodHandle[] {getter, setter});
				}
			} catch (Throwable e) {
				throw new ExceptionInInitializerError(e);
			}
		}

		static Object copy(Object self) throws Throwable {
			Object copy = ALLOCATE.invoke(self.getClass());
			for (Class<?> c = self.getClass(); c != null; c = c.getSuperclass()) {
				for (Field field : (Field[]) GET_FIELDS.invoke(c, false)) {
					if (Modifier.isStatic(field.getModifiers())) continue;
					long offset = (long) GET_OFFSET.invoke(field);
					MethodHandle[] pair = ACCESSORS.get(field.getType().isPrimitive() ? field.getType() : Object.class);
					pair[1].invoke(copy, offset, pair[0].invoke(self, offset));
				}
			}
			return copy;
		}
	}

	private static boolean declares(Class<?> clazz, String name, MethodType type) {
		for (Method m : declaredMethods(clazz)) {
			if (m.getName().equals(name) && m.getReturnType() == type.returnType()
					&& Arrays.equals(m.getParameterTypes(), type.parameterArray())) return true;
		}
		return false;
	}

	/** A method that normally can't be overridden (final, private): it gets another name in mod classes, {@link #override} adds the jump. */
	public static void forceOverrides(String owner, String name, String desc) throws ClassNotFoundException {
		Class<?> ownerClass = findClass(owner);
		for (ClassNode node : ModClasses.all()) {
			ClassNode parent = node;
			while (ModClasses.contains(parent.superName)) parent = ModClasses.get(parent.superName);
			if (!extendsClass(parent.superName, ownerClass)) continue;

			for (MethodNode m : node.methods) {
				if (!m.name.equals(name) || !m.desc.equals(desc)) continue;
				m.name += OVERRIDE;
				if (!declaresInAncestor(node, name, desc)) forcedOverrides.add(new ForcedOverride(owner, name, desc, node.name));
			}
		}
	}

	private static boolean declaresInAncestor(ClassNode node, String name, String desc) {
		for (ClassNode parent = ModClasses.get(node.superName); parent != null; parent = ModClasses.get(parent.superName)) {
			for (MethodNode m : parent.methods) {
				if (m.desc.equals(desc) && (m.name.equals(name) || m.name.equals(name + OVERRIDE))) return true;
			}
		}
		return false;
	}

	/** Adds jumps to the overrides that do not have them: new ones and those whose owner has just been rebuilt. */
	public static void applyForcedOverrides(Set<Class<?>> changed) throws Exception {
		for (ForcedOverride forced : forcedOverrides) {
			Class<?> owner = findClass(forced.owner);
			if (forced.isApplied && !changed.contains(owner)) continue;
			forced.isApplied = true;
			String child = TypeNames.current(forced.child), type = withSelf(forced.owner, forced.desc);
			override(owner, forced.name, forced.desc, child,
					dynamicCall(type, Opcodes.INVOKEVIRTUAL, child, forced.name + OVERRIDE, forced.desc, child));
		}
	}

	private static boolean extendsClass(String name, Class<?> parent) {
		try {
			return parent.isAssignableFrom(findClass(name));
		} catch (ClassNotFoundException e) {
			return false; // support of a mod that is not installed
		}
	}
}
