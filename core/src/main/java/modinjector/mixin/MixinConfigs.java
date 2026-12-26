package modinjector.mixin;

import java.io.File;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import modinjector.Rollback;
import modinjector.mods.ModClasses;
import modinjector.mods.ModReader.ConfigFile;
import modinjector.mods.ModResources;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.FabricUtil;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigSource;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.Config;
import org.spongepowered.asm.mixin.transformer.ext.Extensions;
import org.spongepowered.asm.service.IMixinService;
import org.spongepowered.asm.service.MixinService;

import static modinjector.Environment.classLoader;
import static modinjector.bytecode.ClassTools.bytesAfterMixins;
import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.bytecode.ClassTools.printDebugClasses;
import static modinjector.bytecode.ClassTools.readClass;
import static modinjector.bytecode.ClassTools.supertypes;
import static modinjector.bytecode.Redefinitions.classBytes;
import static modinjector.bytecode.Redefinitions.redefineClass;
import static modinjector.bytecode.Reflection.get;
import static modinjector.bytecode.Reflection.invoke;
import static modinjector.mixin.MethodOverrides.overrideInherited;
import static modinjector.mixin.MixinApplier.delegate;
import static modinjector.mixin.MixinApplier.handlersOf;
import static modinjector.mixin.MixinApplier.postApply;

public final class MixinConfigs {

	/** All classes of the game that mixins were applied to. */
	private static final Set<Class<?>> targets = Rollback.set();
	/** Mods with mixins, Mixin puts their ids into names of methods. */
	private static final Set<String> modIds = Rollback.set();

	public static Set<Class<?>> targets() {
		return Collections.unmodifiableSet(targets);
	}

	public static Set<String> modIds() {
		return Collections.unmodifiableSet(modIds);
	}

	/** Id of the mod that has injected the method, null if it is not from a mixin. */
	public static String modOf(String method) {
		return Arrays.stream(method.split("\\$")).filter(modIds::contains).findFirst().orElse(null);
	}

	public static Object mixinProcessor() throws ReflectiveOperationException {
		Field delegateField = classLoader.getClass().getDeclaredField("delegate");
		delegateField.setAccessible(true);
		Object delegate = delegateField.get(classLoader);
		Field transformerField = delegate.getClass().getDeclaredField("mixinTransformer");
		transformerField.setAccessible(true);
		Object transformer = transformerField.get(delegate);
		Field processorField = transformer.getClass().getDeclaredField("processor");
		processorField.setAccessible(true);
		return processorField.get(transformer);
	}

	public static List<?> mixinConfigs() throws ReflectiveOperationException {
		Object processor = mixinProcessor();
		Field configs = processor.getClass().getDeclaredField("configs");
		configs.setAccessible(true);
		return (List<?>) configs.get(processor);
	}

	/**
	 * Turns hooks of all mixins of the mods on or off, the classes keep them until they are rebuilt.
	 *
	 * @return the classes to rebuild
	 */
	public static Set<Class<?>> switchHooks(Collection<String> mods, boolean isOn) throws ReflectiveOperationException {
		Set<Class<?>> changed = new HashSet<>();
		for (Object config : mixinConfigs()) {
			if (!mods.contains(String.valueOf((Object) ((IMixinConfig) config).getDecoration(FabricUtil.KEY_MOD_ID)))) continue;
			for (Object mixin : (List<?>) get(config, "mixins")) {
				Set<Class<?>> classes = targetsOf((IMixinInfo) mixin);
				ClassNode node = (ClassNode) get(invoke(mixin, "getState"), "classNode");
				if (isOn ? MixinHooks.restore(node) : MixinHooks.remove(node, classes)) changed.addAll(classes);
			}
		}
		return changed;
	}

	/** Loads classes that the game has not used yet: they get the added members of mixins only while being loaded. */
	private static Set<Class<?>> targetsOf(IMixinInfo mixin) {
		Set<Class<?>> result = new HashSet<>();
		for (String target : mixin.getTargetClasses()) {
			try {
				result.add(findClass(target));
			} catch (ClassNotFoundException | NoClassDefFoundError e) {
				System.out.println("[Injector] " + mixin.getClassName() + " skips " + target + ", there is no such class");
			}
		}
		return result;
	}

	// MIXINS

	/** Remembers mixins, their targetClasses and the interfaces they add. Returns the targetClasses. */
	public static Set<Class<?>> collectMixins(List<byte[]> mixins) throws Exception {
		Set<Class<?>> found = new HashSet<>();
		Map<ClassNode, List<String>> nodes = new LinkedHashMap<>();
		for (byte[] mixin : mixins) {
			ClassNode node = readClass(mixin);
			List<String> names = new ArrayList<>();
			for (String target : mixinTargets(node)) {
				try {
					found.add(findClass(target));
					names.add(target);
				} catch (ClassNotFoundException | NoClassDefFoundError e) {
					System.out.println("[Injector] " + node.name + " skips " + target + ", there is no such class");
				}
			}
			if (names.isEmpty()) continue;
			nodes.put(node, names);
			ModClasses.addMixin(node);
		}
		targets.addAll(found);

		for (Map.Entry<ClassNode, List<String>> entry : nodes.entrySet()) {
			ClassNode node = entry.getKey();
			if ((node.access & Opcodes.ACC_INTERFACE) != 0) AddedInterfaces.addAccessor(node.name, entry.getValue());
			else for (String itf : node.interfaces) AddedInterfaces.add(itf, entry.getValue());
		}
		return found;
	}

	/** Mixins of the mods into the class. */
	public static List<ClassNode> mixinsOf(Collection<String> mods, String target) {
		return ModClasses.mixins().stream().filter(name -> mods.contains(ModClasses.owner(name)))
				.map(ModClasses::get).filter(mixin -> mixinTargets(mixin).contains(target)).toList();
	}

	public static List<String> mixinTargets(ClassNode mixin) {
		List<String> targets = new ArrayList<>();
		if (mixin.invisibleAnnotations == null) return targets;

		for (AnnotationNode annotation : mixin.invisibleAnnotations) {
			if (!annotation.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;") || annotation.values == null) continue;

			for (int i = 0; i < annotation.values.size(); i += 2) {
				if (!(annotation.values.get(i + 1) instanceof List)) continue; // priority, remap
				for (Object target : (List<?>) annotation.values.get(i + 1)) { // value = Type, targets = String
					targets.add(target instanceof Type type ? type.getInternalName() : target.toString().replace('.', '/'));
				}
			}
		}
		return targets;
	}

	/**
	 * @param knotClassDelegate instance KnotClassDelegate.class
	 * @param configs           - mixin configs by name
	 * @param changed           - classes that mixins have to be applied to
	 */
	public static void initMixins(Object knotClassDelegate, Map<String, ConfigFile> configs, Set<Class<?>> changed) throws Exception {
		if (changed.isEmpty()) return;
		Object processor = mixinProcessor();
		Field pendingField = processor.getClass().getDeclaredField("pendingConfigs");
		pendingField.setAccessible(true);
		@SuppressWarnings("unchecked")
		List<Object> pendingConfigs = (List<Object>) pendingField.get(processor);

		Map<String, Object> handles = new HashMap<>();
		for (Map.Entry<String, ConfigFile> config : configs.entrySet()) {
			Object mixinConfig = registerConfig(config.getKey(), config.getValue(), handles);
			if (mixinConfig != null) pendingConfigs.add(mixinConfig);
		}

		Field extensionsField = processor.getClass().getDeclaredField("extensions");
		extensionsField.setAccessible(true);
		Method prepareConfigsMethod = processor.getClass().getDeclaredMethod("prepareConfigs", MixinEnvironment.class, Extensions.class);
		prepareConfigsMethod.setAccessible(true);
		prepareConfigsMethod.invoke(processor, MixinEnvironment.getCurrentEnvironment(), extensionsField.get(processor));

		Map<Class<?>, byte[]> bytesAfter = new HashMap<>();
		for (Class<?> klass : changed) bytesAfter.put(klass, bytesAfterMixins(knotClassDelegate, klass.getName()));

		List<Class<?>> keys = new ArrayList<>(bytesAfter.keySet()); // parents before children
		keys.sort(Comparator.comparingInt(klass -> supertypes(klass, new HashSet<>()).size()));

		for (Class<?> aClass : keys) {
			byte[] before = classBytes(aClass);
			if (printDebugClasses) Files.write(new File("before_us_mixins.class").toPath(), before);
			Class<?> oldHandlers = handlersOf(Type.getInternalName(aClass));
			redefineClass(aClass, postApply(readClass(before), readClass(bytesAfter.get(aClass))));
			if (handlersOf(Type.getInternalName(aClass)) != oldHandlers) overrideInherited(aClass); // the same - no mod changes the class anymore
		}
	}

	/** @param handles - registered configs by name: parents of this one are there, and it gets there too */
	private static Object registerConfig(String name, ConfigFile file, Map<String, Object> handles) throws Exception {
		String modId = file.modId();
		JsonObject json = new Gson().fromJson(file.content(), JsonObject.class);
		json.addProperty("required", false);
		Class<?> mixinConfigClazz = Class.forName("org.spongepowered.asm.mixin.transformer.MixinConfig");
		// Mixin has its own version of Gson that reads everything in a different way.
		// It is used here because the config would be empty without it
		Object mixinConfig = new org.spongepowered.include.com.google.gson.Gson().fromJson(new StringReader(json.toString()), mixinConfigClazz);

		Method onLoad = mixinConfigClazz.getDeclaredMethod("onLoad",
				IMixinService.class, String.class, MixinEnvironment.class, IMixinConfigSource.class);
		onLoad.setAccessible(true);
		String uniqueName = modId + "_" + System.currentTimeMillis() + "_" + name;
		ModResources.add(uniqueName, file.content().getBytes(StandardCharsets.UTF_8)); // MixinExtras reads the config again on its own
		MixinEnvironment environment = MixinEnvironment.getDefaultEnvironment();
		Method assignParent = mixinConfigClazz.getDeclaredMethod("assignParent", Config.class);
		assignParent.setAccessible(true);
		if (!(boolean) onLoad.invoke(mixinConfig, MixinService.getService(), uniqueName, environment, (IMixinConfigSource) null)
				|| file.parent() != null && !(boolean) assignParent.invoke(mixinConfig, handles.get(file.parent()))) {
			System.out.println("[Injector] Mixin rejected config " + name + " of " + modId);
			return null;
		}
		((IMixinConfig) mixinConfig).decorate(FabricUtil.KEY_MOD_ID, modId);
		modIds.add(modId);

		Method selectMethod = mixinConfigClazz.getDeclaredMethod("select", MixinEnvironment.class);
		selectMethod.setAccessible(true);
		selectMethod.invoke(mixinConfig, MixinEnvironment.getCurrentEnvironment());
		Method onSelectMethod = mixinConfigClazz.getDeclaredMethod("onSelect");
		onSelectMethod.setAccessible(true);
		onSelectMethod.invoke(mixinConfig);

		Method getHandleMethod = mixinConfigClazz.getDeclaredMethod("getHandle");
		getHandleMethod.setAccessible(true);
		Method registerConfiguration = Mixins.class.getDeclaredMethod("registerConfiguration", Config.class);
		registerConfiguration.setAccessible(true);
		Object handle = getHandleMethod.invoke(mixinConfig);
		registerConfiguration.invoke(null, handle);
		handles.put(name, handle);
		return mixinConfig;
	}
}
