package modinjector.redirect;

import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.google.common.collect.MapMaker;
import modinjector.mixin.AddedFields;
import modinjector.mixin.AddedInterfaces;
import modinjector.mixin.MixinConfigs;
import modinjector.mods.ModClasses;
import modinjector.mods.TypeNames;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.SimpleRemapper;

import static modinjector.Environment.classLoader;
import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.bytecode.ClassTools.supertypes;
import static modinjector.mixin.AddedFields.linkAddedField;
import static modinjector.mixin.MethodOverrides.linkSuper;
import static modinjector.mixin.MixinApplier.handlersOf;
import static modinjector.redirect.AccessWideners.hiddenOwner;
import static modinjector.redirect.FinalFields.setter;

public final class Linker {

	private static final Map<String, Map<Object, Object>> proxies = new ConcurrentHashMap<>();
	private static final Map<Object, Object> proxyOwners = new MapMaker().weakKeys().makeMap();
	/** The class of an object -> methods called through a wrapper, in the form (Object self, Object[] args)Object. */
	private static final Map<Class<?>, Map<Method, MethodHandle>> addedMethods = new ConcurrentHashMap<>();
	private static final Object[] NO_ARGUMENTS = {};

	/** Called when methods of targetClasses have changed. */
	public static void forgetAddedMethods() {
		addedMethods.values().forEach(Map::clear);
	}

	/** Bootstrap of a switch that contains an added interface. */
	public static CallSite typeSwitch(MethodHandles.Lookup lookup, String name, MethodType type, Object... labels) throws Throwable {
		MethodType bootstrap = MethodType.methodType(CallSite.class, MethodHandles.Lookup.class, String.class, MethodType.class, Object[].class);
		Class<?> switches = Class.forName("java.lang.runtime.SwitchBootstraps");
		CallSite original = (CallSite) MethodHandles.lookup().findStatic(switches, "typeSwitch", bootstrap).invoke(lookup, name, type, labels);
		MethodType search = MethodType.methodType(int.class, Object[].class, int.class, Object.class, int.class);
		MethodHandle earlier = MethodHandles.lookup().findStatic(Linker.class, "findEarlierLabel", search).bindTo(labels);
		MethodHandle result = MethodHandles.foldArguments(earlier,
				original.dynamicInvoker().asType(MethodType.methodType(int.class, Object.class, int.class)));
		return new ConstantCallSite(result.asType(type));
	}

	private static int findEarlierLabel(Object[] labels, int found, Object value, int start) {
		if (value == null) return found;
		for (int i = start; i < found && i < labels.length; i++) {
			if (!(labels[i] instanceof Class<?> type) || !AddedInterfaces.isWrapped(Type.getInternalName(type))) continue;
			if (findConverted(type, value) != null) return i;
		}
		return found;
	}

	/** Bootstrap for lambdas implementing an erased (inaccessible) functional interface. */
	public static CallSite lambda(MethodHandles.Lookup ignored, String name, MethodType type,
			String samName, String samDesc, MethodHandle impl, String instantiatedDesc, Object... extras) throws Throwable {
		Class<?> sam = findClass(samName);
		MethodType samType = MethodType.fromMethodDescriptorString(samDesc, classLoader);
		MethodType instantiatedType = MethodType.fromMethodDescriptorString(instantiatedDesc, classLoader);
		List<String> interfaces = new ArrayList<>();
		interfaces.add(samName);
		List<String> bridges = new ArrayList<>();
		for (Object extra : extras) {
			String value = (String) extra;
			if (value.startsWith("(")) bridges.add(value);
			else interfaces.add(value);
		}

		MethodHandle ctor = lambdaConstructor(sam, interfaces, name, samDesc, bridges);
		int captured = type.parameterCount();
		MethodHandle converted = convertArguments(impl);
		List<Class<?>> capturedTypes = capturedTypes(converted, type, captured);
		MethodHandle adapted = converted.asType(instantiatedType.insertParameterTypes(0, capturedTypes))
				.asType(samType.insertParameterTypes(0, capturedTypes));
		if (captured == 0) {
			return new ConstantCallSite(MethodHandles.constant(type.returnType(), ctor.invoke(adapted)));
		}
		MethodType makeType = MethodType.methodType(Object.class, MethodHandle.class, MethodHandle.class, Object[].class);
		MethodHandle factory = MethodHandles.lookup().findStatic(Linker.class, "makeLambda", makeType)
				.bindTo(ctor).bindTo(adapted).asCollector(Object[].class, captured);
		return new ConstantCallSite(factory.asType(type));
	}

	private static List<Class<?>> capturedTypes(MethodHandle impl, MethodType factoryType, int captured) {
		MethodType implType = impl.type();
		boolean fitsFixed = captured <= implType.parameterCount() && (!impl.isVarargsCollector() || captured < implType.parameterCount());
		return (fitsFixed ? implType : factoryType).parameterList().subList(0, captured);
	}

	private static Object makeLambda(MethodHandle ctor, MethodHandle impl, Object... captured) throws Throwable {
		return ctor.invoke(MethodHandles.insertArguments(impl, 0, captured));
	}

	/** Defines a hidden nestmate of sam so even private and package-private functional interfaces can be implemented. */
	private static MethodHandle lambdaConstructor(Class<?> sam, List<String> interfaces, String methodName,
			String samDesc, List<String> bridges) throws ReflectiveOperationException {
		Class<?> nest = sam;
		if (nest.getClassLoader() != classLoader) {
			for (String itf : interfaces) {
				Class<?> candidate = findClass(itf);
				if (candidate.getClassLoader() == classLoader) {
					nest = candidate;
					break;
				}
			}
		}
		String className = Type.getInternalName(nest) + "$Lambda";
		String handleDesc = Type.getDescriptor(MethodHandle.class);
		ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
		cw.visit(Opcodes.V17, Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC, className, null, "java/lang/Object", interfaces.toArray(new String[0]));
		cw.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "target", handleDesc, null, null).visitEnd();

		MethodVisitor init = cw.visitMethod(0, "<init>", "(" + handleDesc + ")V", null, null);
		init.visitCode();
		init.visitVarInsn(Opcodes.ALOAD, 0);
		init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
		init.visitVarInsn(Opcodes.ALOAD, 0);
		init.visitVarInsn(Opcodes.ALOAD, 1);
		init.visitFieldInsn(Opcodes.PUTFIELD, className, "target", handleDesc);
		init.visitInsn(Opcodes.RETURN);
		init.visitMaxs(0, 0);
		init.visitEnd();

		emitLambdaMethod(cw, className, handleDesc, methodName, samDesc, true);
		for (String bridge : bridges) emitLambdaMethod(cw, className, handleDesc, methodName, bridge, false);
		cw.visitEnd();

		MethodHandles.Lookup hidden = lookupIn(nest).defineHiddenClass(cw.toByteArray(), true, MethodHandles.Lookup.ClassOption.NESTMATE);
		return hidden.findConstructor(hidden.lookupClass(), MethodType.methodType(void.class, MethodHandle.class));
	}

	private static void emitLambdaMethod(ClassWriter cw, String className, String handleDesc, String name, String desc, boolean exact) {
		MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, name, desc, null, null);
		mv.visitCode();
		mv.visitVarInsn(Opcodes.ALOAD, 0);
		mv.visitFieldInsn(Opcodes.GETFIELD, className, "target", handleDesc);
		int slot = 1;
		for (Type arg : Type.getArgumentTypes(desc)) {
			mv.visitVarInsn(arg.getOpcode(Opcodes.ILOAD), slot);
			slot += arg.getSize();
		}
		mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, Type.getInternalName(MethodHandle.class), exact ? "invokeExact" : "invoke", desc, false);
		mv.visitInsn(Type.getReturnType(desc).getOpcode(Opcodes.IRETURN));
		mv.visitMaxs(0, 0);
		mv.visitEnd();
	}

	/**
	 * Bootstrap for {@link CodeRedirector#redirect}. All Knot classes are in one module, so privateLookupIn gives full access.
	 *
	 * @param opcode - the replaced instruction (negative - access to an added field)
	 * @param caller - the class that makes the super call
	 */
	public static CallSite link(MethodHandles.Lookup ignored, String indyName, MethodType type,
			int opcode, String owner, String name, String desc, String caller) throws Throwable {
		if (AddedInterfaces.isAccessor(owner) && desc.startsWith("(")) return new ConstantCallSite(linkAccessor(type, opcode, owner, name, desc));

		Class<?> clazz = findClass(owner);
		Class<?> addedOwner = desc.startsWith("(") ? null : AddedFields.ownerOf(clazz, name);
		if (addedOwner != null) return new ConstantCallSite(linkAddedField(type, Math.abs(opcode), addedOwner, Type.getInternalName(addedOwner) + "." + name));

		Class<?> hiddenOwner = hiddenOwner(clazz, name, desc);
		if (hiddenOwner != null) clazz = hiddenOwner;
		MethodHandle handle = switch (opcode) {
			case Opcodes.GETFIELD, Opcodes.GETSTATIC, Opcodes.PUTFIELD, Opcodes.PUTSTATIC -> linkField(opcode, clazz, name, desc);
			case Opcodes.CHECKCAST, Opcodes.INSTANCEOF, Opcodes.ANEWARRAY, Opcodes.LDC -> linkType(opcode, clazz);
			default -> linkMethod(opcode, clazz, name, desc, caller);
		};
		return new ConstantCallSite(convertArguments(handle).asType(type));
	}

	/** Full access to classes of the game and mods, for the JDK only to what is public. */
	private static MethodHandles.Lookup lookupIn(Class<?> clazz) throws IllegalAccessException {
		MethodHandles.Lookup lookup = MethodHandles.lookup();
		return clazz.getClassLoader() == classLoader ? MethodHandles.privateLookupIn(clazz, lookup) : lookup;
	}

	private static MethodHandle linkField(int opcode, Class<?> owner, String name, String desc) throws ReflectiveOperationException {
		MethodHandles.Lookup lookup = lookupIn(owner);
		String fieldDesc = AddedInterfaces.isAccessor(Type.getInternalName(owner)) ? patchedDesc(desc) : desc;
		Class<?> type = MethodType.fromMethodDescriptorString("()" + fieldDesc, classLoader).returnType();
		return switch (opcode) {
			case Opcodes.GETFIELD -> lookup.findGetter(owner, name, type);
			case Opcodes.GETSTATIC -> lookup.findStaticGetter(owner, name, type);
			default -> setter(lookup, owner, name);
		};
	}

	/** @param caller - the class that makes the super call */
	private static MethodHandle linkMethod(int opcode, Class<?> owner, String name, String desc, String caller) throws Throwable {
		MethodType type = MethodType.fromMethodDescriptorString(desc, classLoader);
		MethodHandles.Lookup lookup = lookupIn(opcode == Opcodes.INVOKESPECIAL ? findClass(caller) : owner);
		return switch (opcode) {
			case Opcodes.INVOKESTATIC -> lookup.findStatic(owner, name, type);
			case Opcodes.NEW -> lookup.findConstructor(owner, type);
			case Opcodes.INVOKESPECIAL -> {
				MethodHandle handle = linkSuper(lookup, owner, name, desc, type);
				yield handle == null ? lookup.findSpecial(owner, name, type, lookup.lookupClass()) : handle;
			}
			default -> linkVirtual(lookup, owner, name, desc, type);
		};
	}

	private static MethodHandle linkType(int opcode, Class<?> type) throws ReflectiveOperationException {
		return switch (opcode) {
			case Opcodes.CHECKCAST -> convert(type);
			case Opcodes.ANEWARRAY -> MethodHandles.arrayConstructor(type.arrayType());
			case Opcodes.LDC -> MethodHandles.constant(Class.class, type);
			default -> { // INSTANCEOF
				MethodHandle test = isInstance(AddedInterfaces.implementors(Type.getInternalName(type)));
				if (!AddedInterfaces.hasWrapped()) yield test;
				MethodType unwrapType = MethodType.methodType(Object.class, Object.class);
				yield MethodHandles.filterArguments(test, 0, MethodHandles.lookup().findStatic(Linker.class, "unwrap", unwrapType));
			}
		};
	}

	/** Wraps the arguments that are passed as an added interface. */
	private static MethodHandle convertArguments(MethodHandle handle) throws ReflectiveOperationException {
		if (!AddedInterfaces.hasWrapped()) return handle;
		MethodHandle result = handle;
		for (int i = 0; i < handle.type().parameterCount(); i++) {
			Class<?> argument = handle.type().parameterType(i);
			if (!argument.isInterface() || !AddedInterfaces.isWrapped(Type.getInternalName(argument))) continue;
			result = MethodHandles.filterArguments(result, i, convert(argument).asType(MethodType.methodType(argument, Object.class)));
		}
		return result;
	}

	public static MethodHandle convert(Class<?> type) throws ReflectiveOperationException {
		MethodType convertType = MethodType.methodType(Object.class, Class.class, Object.class);
		return MethodHandles.lookup().findStatic(Linker.class, "convert", convertType).bindTo(type);
	}

	public static Object unwrap(Object object) {
		return object instanceof Proxy ? proxyOwners.getOrDefault(object, object) : object;
	}

	/** A cast that wraps targetClass in an added interface of another mod or library, and unwraps it back. */
	public static Object convert(Class<?> type, Object object) {
		Object result = object == null || type.isInstance(object) ? object : findConverted(type, object);
		return result == null ? type.cast(object) : result;
	}

	public static Object findConverted(Class<?> type, Object object) {
		Object owner = proxyOwners.get(object);
		if (type.isInstance(owner)) return owner;

		Object self = owner == null ? object : owner;
		for (String target : AddedInterfaces.wrappedTargets(Type.getInternalName(type))) {
			try {
				if (!findClass(target).isInstance(self)) continue;
			} catch (ClassNotFoundException e) {
				throw new IllegalStateException(e);
			}
			// the wrapper holds the object, so the wrapper is kept by a weak reference
			Map<Object, Object> cache = proxies.computeIfAbsent(Type.getInternalName(type), k -> new MapMaker().weakKeys().weakValues().makeMap());
			return cache.computeIfAbsent(self, k -> {
				Map<Method, MethodHandle> methods = addedMethods.computeIfAbsent(self.getClass(), c -> new ConcurrentHashMap<>());
				InvocationHandler handler = (proxy, method, args) -> invokeAdded(self, target, methods, proxy, method, args);
				Object proxy = Proxy.newProxyInstance(classLoader, new Class<?>[] {type}, handler);
				proxyOwners.put(proxy, self);
				return proxy;
			});
		}
		return null;
	}

	private static Object invokeAdded(Object self, String target, Map<Method, MethodHandle> methods,
			Object proxy, Method method, Object[] args) throws Throwable {
		MethodHandle handle = methods.get(method);
		if (handle == null) {
			if (method.getName().equals("equals") && method.getDeclaringClass() == Object.class) {
				return self.equals(proxyOwners.getOrDefault(args[0], args[0]));
			}

			String desc = Type.getMethodDescriptor(method);
			handle = findAdded(self.getClass(), method.getName(), desc.substring(1));
			if (handle == null) {
				try {
					MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(findClass(target), MethodHandles.lookup());
					handle = lookup.findVirtual(findClass(target), method.getName(), MethodType.fromMethodDescriptorString(desc, classLoader));
				} catch (NoSuchMethodException e) {
					if (!method.isDefault()) throw new AbstractMethodError(target + "." + method.getName() + desc);
					return InvocationHandler.invokeDefault(proxy, method, args);
				}
			}
			handle = handle.asFixedArity().asType(handle.type().generic()).asSpreader(Object[].class, method.getParameterCount());
			methods.put(method, handle);
		}
		Object[] arguments = args == null ? NO_ARGUMENTS : args;
		return (Object) handle.invokeExact(self, arguments);
	}

	/** Mixin renames static methods to name$modid_$md$... or modid$name_$md$... */
	public static boolean isRenamed(String actual, String name) {
		int end = actual.indexOf("_$md$");
		if (end < 0) return false;
		String base = actual.substring(0, end);
		if (base.equals(name)) return true;
		for (String id : MixinConfigs.modIds()) {
			String rest = name.startsWith(id) && name.length() > id.length() + 1 ? name.substring(id.length() + 1) : name;
			if (base.equals(id + "$" + rest) || base.equals(rest + "$" + id)) return true;
		}
		return false;
	}

	public static MethodHandle findStatic(Class<?> owner, String name, String args, boolean isStatic) throws IllegalAccessException {
		if (owner == null) return null;
		for (Method m : owner.getMethods()) {
			boolean sameName = m.getName().equals(name) || isStatic && isRenamed(m.getName(), name);
			if (!sameName || m.getDeclaringClass() != owner) continue;
			String desc = Type.getMethodDescriptor(m).substring(1);
			if (!isStatic) desc = desc.substring(Type.getType(m.getParameterTypes()[0]).getDescriptor().length());
			if (desc.equals(args)) return MethodHandles.lookup().unreflect(m);
		}
		return null;
	}

	/** The method that mixins added to the class or to the nearest of its parents, null if there is none. */
	private static MethodHandle findAdded(Class<?> type, String name, String args) throws IllegalAccessException {
		for (Class<?> c : supertypes(type, new LinkedHashSet<>())) {
			MethodHandle method = findStatic(handlersOf(Type.getInternalName(c)), name, args, false);
			if (method != null) return method;
		}
		return null;
	}

	/** The JVM does not know methods that mixins added to parents of the class, and that children may have their own. */
	private static MethodHandle linkVirtual(MethodHandles.Lookup lookup, Class<?> owner, String name, String desc, MethodType type) throws ReflectiveOperationException {
		try {
			return lookup.findVirtual(owner, name, type);
		} catch (NoSuchMethodException e) {
			String args = desc.substring(1);
			MethodHandle result = findAdded(owner, name, args);
			List<Class<?>> children = overriding(Set.of(owner), name, args);
			if (result == null && children.isEmpty()) {
				args = patchedDesc(desc).substring(1);
				result = findAdded(owner, name, args);
				children = overriding(Set.of(owner), name, args);
			}
			if (result == null && children.isEmpty()) throw e;
			if (result == null) result = findOwn(owner, name, MethodType.fromMethodDescriptorString("(" + args, classLoader));
			for (Class<?> child : children) result = ifInstance(child, findAdded(child, name, args).asType(result.type()), result);
			return result;
		}
	}

	private static MethodHandle ifInstance(Class<?> type, MethodHandle handle, MethodHandle otherwise) throws ReflectiveOperationException {
		MethodType testType = MethodType.methodType(boolean.class, handle.type().parameterType(0));
		return MethodHandles.guardWithTest(isInstance(List.of(Type.getInternalName(type))).asType(testType), handle, otherwise);
	}

	/** Children of the classes with a method of their own instead of the added one. */
	private static List<Class<?>> overriding(Set<Class<?>> parents, String name, String args) throws IllegalAccessException {
		List<Class<?>> result = new ArrayList<>();
		for (Class<?> target : MixinConfigs.targets()) {
			boolean isChild = !parents.contains(target) && parents.stream().anyMatch(parent -> parent.isAssignableFrom(target));
			if (isChild && findStatic(handlersOf(Type.getInternalName(target)), name, args, false) != null) result.add(target);
		}
		return parentsFirst(result);
	}

	private static List<Class<?>> parentsFirst(Collection<Class<?>> classes) {
		return classes.stream().sorted(Comparator.comparingInt(c -> supertypes(c, new HashSet<>()).size())).toList();
	}

	private static MethodHandle isInstance(List<String> classes) throws ReflectiveOperationException {
		MethodType testType = MethodType.methodType(boolean.class, Object.class);
		MethodHandle isInstance = MethodHandles.lookup().findVirtual(Class.class, "isInstance", testType);
		MethodHandle yes = MethodHandles.dropArguments(MethodHandles.constant(boolean.class, true), 0, Object.class);
		MethodHandle result = MethodHandles.dropArguments(MethodHandles.constant(boolean.class, false), 0, Object.class);
		for (String name : classes) {
			result = MethodHandles.guardWithTest(isInstance.bindTo(findClass(name)), yes, result);
		}
		return result;
	}

	/** How a descriptor looks in the loaded classes of mods, see {@link CodeRedirector#patchModClass}. */
	private static String patchedDesc(String desc) {
		Map<String, String> types = TypeNames.replacements();
		SimpleRemapper remapper = new SimpleRemapper(types);
		return desc.startsWith("(") ? remapper.mapMethodDesc(desc) : remapper.mapDesc(desc);
	}

	/** The method of targetClass itself. If there is none, only calls with such an object fail, as they do in the JVM. */
	private static MethodHandle findOwn(Class<?> target, String name, MethodType type) throws ReflectiveOperationException {
		try {
			return lookupIn(target).findVirtual(target, name, type);
		} catch (NoSuchMethodException e) {
			String message = target.getName() + " does not implement " + name + type;
			MethodType failType = MethodType.methodType(void.class, String.class);
			MethodHandle fail = MethodHandles.lookup().findStatic(Linker.class, "failAbstract", failType).bindTo(message);
			return MethodHandles.foldArguments(MethodHandles.empty(type.insertParameterTypes(0, target)), fail);
		}
	}

	private static void failAbstract(String message) {
		throw new AbstractMethodError(message);
	}

	/** An existing method of targetClass with the same name as an @Accessor or @Invoker, null if there is none. */
	private static MethodHandle findExisting(Class<?> target, String name, MethodType type, boolean isStatic) throws IllegalAccessException {
		MethodHandles.Lookup lookup = lookupIn(target);
		try {
			return isStatic ? lookup.findStatic(target, name, type) : lookup.findVirtual(target, name, type);
		} catch (NoSuchMethodException e) {
			return null;
		}
	}

	private static MethodHandle linkAccessor(MethodType type, int opcode, String owner, String name, String desc) throws ReflectiveOperationException {
		boolean isStatic = opcode == Opcodes.INVOKESTATIC;
		boolean isMixin = ModClasses.isMixin(owner);
		MethodType method = MethodType.fromMethodDescriptorString(desc, classLoader);
		String args = (isStatic ? type : type.dropParameterTypes(0, 1)).toMethodDescriptorString().substring(1);
		MethodHandle result = null;

		if (!isMixin) {
			Class<?> itf = findClass(owner);
			MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(itf, MethodHandles.lookup());
			MethodType patched = MethodType.fromMethodDescriptorString(patchedDesc(desc), classLoader);
			result = (isStatic ? lookup.findStatic(itf, name, patched) : lookup.findVirtual(itf, name, patched)).asType(type);
			if (isStatic) return result;
		}

		Set<Class<?>> implementors = new LinkedHashSet<>();
		for (String target : AddedInterfaces.accessorTargets(owner)) implementors.add(findClass(target));
		if (!isStatic) implementors.addAll(overriding(implementors, name, args));
		for (Class<?> implementor : parentsFirst(implementors)) { // the last one is checked first
			MethodHandle handle = isStatic ? findStatic(handlersOf(Type.getInternalName(implementor)), name, args, true) : findAdded(implementor, name, args);
			if (handle == null) handle = isMixin ? findExisting(implementor, name, method, isStatic) : findOwn(implementor, name, method);
			if (handle == null) continue;
			handle = handle.asType(type);
			result = result == null || isStatic ? handle : ifInstance(implementor, handle, result);
		}
		if (result == null) throw new NoSuchMethodException(owner + "." + name + desc);
		return result;
	}
}
