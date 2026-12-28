package modinjector.bytecode;

import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashSet;

import modinjector.game.Names;

import static modinjector.bytecode.ClassTools.supertypes;

/** Access to private members by name. The injector is compiled without Minecraft and reaches the whole game this way. */
public final class Reflection {

	public static Field field(Class<?> owner, String name) throws NoSuchFieldException {
		for (Class<?> c = owner; c != null; c = c.getSuperclass()) {
			for (Field field : c.getDeclaredFields()) {
				if (!field.getName().equals(name) && !Names.toMojang(field.getName()).equals(name)) continue;
				field.setAccessible(true);
				return field;
			}
		}
		throw new NoSuchFieldException(owner.getName() + "." + name);
	}

	/** @param self - an object, or a class for a static field */
	public static Object get(Object self, String name) throws ReflectiveOperationException {
		return self instanceof Class ? field((Class<?>) self, name).get(null) : field(self.getClass(), name).get(self);
	}

	/** @param self - an object, or a class for a static method */
	public static Object invoke(Object self, String name, Object... arguments) throws ReflectiveOperationException {
		boolean isStatic = self instanceof Class;
		for (Class<?> c : supertypes(isStatic ? (Class<?>) self : self.getClass(), new LinkedHashSet<>())) {
			for (Method method : c.getDeclaredMethods()) {
				if (!method.getName().equals(name) && !Names.toMojang(method.getName()).equals(name) || method.isBridge()) continue;
				if (Modifier.isStatic(method.getModifiers()) != isStatic || !accepts(method.getParameterTypes(), arguments)) continue;
				method.setAccessible(true);
				try {
					return method.invoke(isStatic ? null : self, arguments);
				} catch (InvocationTargetException e) {
					throw ClassTools.<RuntimeException>sneaky(e.getCause());
				}
			}
		}
		throw new NoSuchMethodException((isStatic ? self : self.getClass()) + "." + name);
	}

	public static Object create(Class<?> clazz, Object... arguments) throws ReflectiveOperationException {
		for (Constructor<?> constructor : clazz.getDeclaredConstructors()) {
			if (!accepts(constructor.getParameterTypes(), arguments)) continue;
			constructor.setAccessible(true);
			return constructor.newInstance(arguments);
		}
		throw new NoSuchMethodException(clazz.getName() + ".<init>");
	}

	private static boolean accepts(Class<?>[] parameters, Object[] arguments) {
		if (parameters.length != arguments.length) return false;
		for (int i = 0; i < parameters.length; i++) {
			Class<?> type = MethodType.methodType(parameters[i]).wrap().returnType(); // Integer for int
			if (arguments[i] == null ? parameters[i].isPrimitive() : !type.isInstance(arguments[i])) return false;
		}
		return true;
	}
}
