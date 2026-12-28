package modinjector.mixin;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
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
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.impl.launch.FabricLauncherBase;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.FabricUtil;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.Mixins;
import org.spongepowered.asm.mixin.extensibility.IMixinConfig;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.service.MixinService;

import static modinjector.Environment.classLoader;
import static modinjector.bytecode.ClassTools.bytesAfterMixins;
import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.bytecode.ClassTools.newName;
import static modinjector.bytecode.ClassTools.readClass;
import static modinjector.bytecode.ClassTools.supertypes;
import static modinjector.bytecode.Redefinitions.classBytes;
import static modinjector.bytecode.Redefinitions.redefineClass;
import static modinjector.bytecode.Reflection.get;
import static modinjector.bytecode.Reflection.invoke;
import static modinjector.mixin.MethodOverrides.overrideInherited;
import static modinjector.mixin.MethodOverrides.withoutJumps;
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
		return get(get(get(classLoader, "delegate"), "mixinTransformer"), "processor");
	}

	public static List<?> mixinConfigs() throws ReflectiveOperationException {
		return (List<?>) get(mixinProcessor(), "configs");
	}

	/**
	 * Changes which hooks all mixins of the mods have, the classes keep the old ones until they are rebuilt.
	 *
	 * @return the classes to rebuild
	 */
	public static Set<Class<?>> switchHooks(Collection<String> mods, Hooks kept) throws ReflectiveOperationException {
		Set<Class<?>> changed = new HashSet<>();
		for (IMixinInfo mixin : usedMixins(mods)) {
			Set<Class<?>> classes = targetsOf(mixin);
			if (MixinHooks.keep(kept, nodeOf(mixin), classes)) changed.addAll(classes);
		}
		return changed;
	}

	/** Makes Mixin forget old versions of the mods. Returns the classes to rebuild. */
	public static Set<Class<?>> removeMixins(Set<String> mods) throws ReflectiveOperationException {
		Set<Class<?>> changed = new HashSet<>();
		for (IMixinInfo mixin : usedMixins(mods)) changed.addAll(targetsOf(mixin));
		mixinConfigs().removeAll(configsOf(mods));
		for (Class<?> target : changed) Initializers.remember(readClass(bytesAfterMixins(target.getName())));
		return changed;
	}

	/** Mixins that have lost some hooks -> their methods now. */
	public static Map<ClassNode, List<MethodNode>> changedMixins() {
		return MixinHooks.changed();
	}

	/** Mixins of the mods without those that the mods themselves have turned down, for example because they are for another mod. */
	public static List<IMixinInfo> usedMixins(Collection<String> mods) throws ReflectiveOperationException {
		List<IMixinInfo> mixins = new ArrayList<>();
		for (Object config : configsOf(mods)) for (Object mixin : (List<?>) get(config, "mixins")) mixins.add((IMixinInfo) mixin);
		return mixins;
	}

	public static ClassNode nodeOf(IMixinInfo mixin) throws ReflectiveOperationException {
		return (ClassNode) get(invoke(mixin, "getState"), "classNode");
	}

	private static List<?> configsOf(Collection<String> mods) throws ReflectiveOperationException {
		return mixinConfigs().stream().filter(config -> isFrom(mods, (IMixinConfig) config)).toList();
	}

	/** Fabric marks configs with ids of their mods, but not those that a mod has added by itself. */
	private static boolean isFrom(Collection<String> mods, IMixinConfig config) {
		if (config.hasDecoration(FabricUtil.KEY_MOD_ID)) return mods.contains(config.<String>getDecoration(FabricUtil.KEY_MOD_ID));
		return mods.stream().flatMap(mod -> FabricLoader.getInstance().getModContainer(mod).stream()).anyMatch(mod -> mod.findPath(config.getName()).isPresent());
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

	/**
	 * Remembers mixins, their targetClasses and the interfaces they add. Returns the targetClasses already loaded or outside newClasses.
	 * Targets in newClasses are added to deferred so they are patched before loading.
	 */
	public static Set<Class<?>> collectMixins(List<byte[]> mixins, Set<String> newClasses, Set<String> deferred) throws Exception {
		Set<Class<?>> found = new HashSet<>();
		Map<ClassNode, List<String>> nodes = new LinkedHashMap<>();
		for (byte[] mixin : mixins) {
			ClassNode node = readClass(mixin);
			List<String> names = new ArrayList<>();
			for (String target : mixinTargets(node)) {
				try {
					if (ModClasses.isLeftover(target)) throw new ClassNotFoundException(target);
					if (newClasses.contains(target) && !FabricLauncherBase.getLauncher().isClassLoaded(target.replace('/', '.'))) {
						deferred.add(target);
					} else {
						found.add(findClass(target));
					}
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
			for (String itf : node.interfaces) AddedInterfaces.add(itf, entry.getValue());
		}
		return found;
	}

	/** Adds newly loaded mod classes that mixins target, skipping ones that cannot be linked without optional dependencies. */
	public static void collectDeferred(Set<String> deferred, Set<Class<?>> changed) {
		for (String target : deferred) {
			if (!FabricLauncherBase.getLauncher().isClassLoaded(target.replace('/', '.'))) continue;
			try {
				Class<?> clazz = findClass(target);
				clazz.getDeclaredMethods();
				changed.add(clazz);
				targets.add(clazz);
			} catch (ClassNotFoundException | LinkageError e) {
				System.out.println("[Injector] Skipped mixin target " + target + ", it needs " + e.getMessage());
			}
		}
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
	 * @param configs - mixin configs by name
	 * @param changed - classes that mixins have to be applied to
	 */
	public static void initMixins(Map<String, ConfigFile> configs, Set<Class<?>> changed) throws Exception {
		if (changed.isEmpty()) return;
		Object processor = mixinProcessor();
		@SuppressWarnings("unchecked")
		List<Object> pendingConfigs = (List<Object>) get(processor, "pendingConfigs");

		Map<String, Object> handles = new HashMap<>();
		for (Map.Entry<String, ConfigFile> config : configs.entrySet()) {
			Object mixinConfig = registerConfig(config.getKey(), config.getValue(), handles);
			if (mixinConfig != null) pendingConfigs.add(mixinConfig);
		}

		invoke(processor, "prepareConfigs", MixinEnvironment.getCurrentEnvironment(), get(processor, "extensions"));

		Map<Class<?>, byte[]> bytesAfter = new HashMap<>();
		for (Class<?> klass : changed) {
			byte[] clean = targets.contains(klass) ? null : withoutJumps(klass);
			if (clean == null) bytesAfter.put(klass, bytesAfterMixins(klass.getName()));
			else redefineClass(klass, clean);
		}

		List<Class<?>> keys = new ArrayList<>(bytesAfter.keySet()); // parents before children
		keys.sort(Comparator.comparingInt(klass -> supertypes(klass, new HashSet<>()).size()));

		for (Class<?> aClass : keys) {
			byte[] before;
			try {
				before = classBytes(aClass);
			} catch (IllegalStateException e) {
				if (!ModClasses.contains(Type.getInternalName(aClass))) throw e;
				System.out.println("[Injector] Skipped mixin target " + aClass.getName() + ", it can't be linked");
				continue;
			}
			Class<?> oldHandlers = handlersOf(Type.getInternalName(aClass));
			redefineClass(aClass, postApply(readClass(before), OwnChanges.repeat(aClass, readClass(bytesAfter.get(aClass)))));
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

		String uniqueName = newName(modId) + "_" + name;
		ModResources.add(modId, uniqueName, file.content().getBytes(StandardCharsets.UTF_8)); // MixinExtras reads the config again on its own
		MixinEnvironment environment = MixinEnvironment.getDefaultEnvironment();
		if (!(boolean) invoke(mixinConfig, "onLoad", MixinService.getService(), uniqueName, environment, null)
				|| file.parent() != null && !(boolean) invoke(mixinConfig, "assignParent", handles.get(file.parent()))) {
			System.out.println("[Injector] Mixin rejected config " + name + " of " + modId);
			return null;
		}
		((IMixinConfig) mixinConfig).decorate(FabricUtil.KEY_MOD_ID, modId);
		Class<?> decorator = Class.forName("net.fabricmc.loader.impl.launch.FabricMixinBootstrap$MixinConfigDecorator");
		((IMixinConfig) mixinConfig).decorate(FabricUtil.KEY_COMPATIBILITY,
				invoke(decorator, "getMixinCompat", FabricLoader.getInstance().getModContainer(modId).orElseThrow()));
		modIds.add(modId);

		invoke(mixinConfig, "select", MixinEnvironment.getCurrentEnvironment());
		invoke(mixinConfig, "onSelect");
		Object handle = invoke(mixinConfig, "getHandle");
		invoke(Mixins.class, "registerConfiguration", handle);
		handles.put(name, handle);
		return mixinConfig;
	}
}
