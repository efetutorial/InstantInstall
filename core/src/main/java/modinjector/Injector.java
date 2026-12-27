package modinjector;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.function.Predicate;
import java.util.function.Supplier;

import modinjector.bytecode.ClassTools;
import modinjector.bytecode.Redefinitions;
import modinjector.game.Callbacks;
import modinjector.game.EventReplay;
import modinjector.game.Game;
import modinjector.game.LateRegistration;
import modinjector.game.ResourceReload;
import modinjector.game.SoundRestart;
import modinjector.mixin.AddedInterfaces;
import modinjector.mixin.ConstructorHooks;
import modinjector.mixin.FieldStorage;
import modinjector.mixin.MethodOverrides;
import modinjector.mixin.MixinConfigs;
import modinjector.mods.ClassRenamer;
import modinjector.mods.ModClasses;
import modinjector.mods.ModReader.Code;
import modinjector.mods.ModReader.ConfigFile;
import modinjector.mods.ModResources;
import modinjector.redirect.AccessWideners;
import modinjector.redirect.CodeRedirector;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.discovery.ModCandidateImpl;
import org.objectweb.asm.tree.ClassNode;

import static modinjector.Environment.classLoader;
import static modinjector.ModRegistry.register;
import static modinjector.Natives.deoptimizeReaders;
import static modinjector.bytecode.ClassTools.loadClass;
import static modinjector.bytecode.ClassTools.supertypes;
import static modinjector.bytecode.Redefinitions.applyRedefinitions;
import static modinjector.bytecode.Redefinitions.applyToMods;
import static modinjector.bytecode.Redefinitions.collect;
import static modinjector.bytecode.Redefinitions.discard;
import static modinjector.game.Game.attempt;
import static modinjector.mixin.MethodOverrides.applyForcedOverrides;
import static modinjector.mixin.MethodOverrides.hasJumps;
import static modinjector.mixin.MethodOverrides.overriddenJdkNames;
import static modinjector.mixin.MixinConfigs.collectMixins;
import static modinjector.mixin.MixinConfigs.initMixins;
import static modinjector.mixin.MixinConfigs.mixinConfigs;
import static modinjector.mods.ModReader.readMod;
import static modinjector.mods.ModReader.sortClasses;
import static modinjector.redirect.AccessWideners.applyAccessWidener;
import static modinjector.redirect.BridgeInstaller.createBridge;
import static modinjector.redirect.BridgeInstaller.patchesApplied;
import static modinjector.redirect.FinalFields.openWrittenFields;
import static modinjector.redirect.GameRewriter.watchChangedClasses;
import static modinjector.redirect.Linker.forgetAddedMethods;
import static modinjector.redirect.ReflectionPatcher.expose;
import static modinjector.redirect.ReflectionPatcher.exposeAgain;

public final class Injector {

	private static boolean isStarted;
	private static int updates;

	/**
	 * Loads mods that may need each other. The game notices nothing until {@link Redefinitions#applyRedefinitions}.
	 *
	 * @param jars - whole mods with their nested jars
	 * @param replaced - ids of loaded mods, the last jar has their new versions. They work until the new ones do
	 * @return whether the mods work now, otherwise the game is not changed
	 */
	public static boolean load(List<byte[]> jars, Set<String> replaced) {
		synchronized (Environment.class) {
			Runnable rollback = () -> {};
			Set<String> ids = new HashSet<>(replaced);
			String update = "updated" + ++updates;
			Set<String> old = ModClasses.disown(replaced, update);
			Thread.currentThread().setContextClassLoader(Injector.class.getClassLoader()); // for ServiceLoader
			try {
				if (!isStarted) start();
				if (!replaced.isEmpty()) Callbacks.turnOff(replaced, true); // listeners of the new versions wait for their mixins
				collect();
				Runnable registrations = LateRegistration.snapshot(), state = snapshot();
				rollback = () -> {
					state.run();
					registrations.run();
				};
				List<byte[]> files = new ArrayList<>(jars);
				Predicate<String> stays = id -> !replaced.contains(id) && FabricLoaderImpl.INSTANCE.isModLoaded(id);
				if (!replaced.isEmpty()) files.add(ClassRenamer.rename(files.remove(files.size() - 1), update, stays));
				Set<Class<?>> released = MixinConfigs.removeMixins(replaced);
				LateRegistration.removeListeners(old);
				ModRegistry.remove(replaced);

				Map<ModCandidateImpl, Map<String, byte[]>> mods = new LinkedHashMap<>();
				for (byte[] jar : files) readMod(jar, "injected mod", mods);
				if (mods.isEmpty()) throw new IllegalArgumentException("Nothing to load");
				for (ModCandidateImpl mod : mods.keySet()) ids.add(mod.getId());
				Method addMod = FabricLoaderImpl.class.getDeclaredMethod("addMod", ModCandidateImpl.class);
				addMod.setAccessible(true);
				for (ModCandidateImpl mod : mods.keySet()) addMod.invoke(FabricLoaderImpl.INSTANCE, mod); // mixin plugins already look for their mod
				Set<Class<?>> changed = applyMods(mods, released);
				applyToMods();
				EventReplay events = new EventReplay();
				boolean hasNewEntries = register(mods); // mixins are enabled last, otherwise the game would call them before the mod is ready
				applyRedefinitions();
				attempt(() -> replaceListeners(old, replaced));
				attempt(() -> catchUp(mods, ids, changed, events, hasNewEntries));
				System.out.println("[Injector] Finished");
				return true;
			} catch (Throwable throwable) {
				System.out.println("[Injector] The mod is not loaded, the game is not changed");
				throwable.printStackTrace();
				discard();
				rollback.run();
				Set<String> failed = ModClasses.disown(ids, "failed"); // entrypoints may have added listeners
				ModClasses.own(replaced, update);
				attempt(() -> replaceListeners(failed, replaced));
				return false;
			} finally {
				discard();
			}
		}
	}

	private static void replaceListeners(Set<String> old, Set<String> current) throws ReflectiveOperationException {
		if (!old.isEmpty()) Callbacks.turnOff(old, true);
		if (!current.isEmpty()) Callbacks.turnOn(current);
	}

	/** The mods work already, here they get what they have missed since the start of the game. An error can't undo the loading anymore. */
	private static void catchUp(Map<ModCandidateImpl, Map<String, byte[]>> mods, Set<String> ids, Set<Class<?>> changed, EventReplay events, boolean hasNewEntries) throws ReflectiveOperationException {
		patchesApplied();
		forgetAddedMethods();
		for (Class<?> target : changed) expose(target);
		Object client = Game.client();
		if (client != null) {
			((Executor) client).execute(() -> attempt(() -> SoundRestart.run(client, ids)));
			((Executor) client).execute(() -> attempt(() -> ConstructorHooks.run(client, ids)));
		}
		events.run();
		ResourceReload.run(mods, hasNewEntries);
	}

	private static void start() throws Exception {
		if (!classLoader.getClass().getName().endsWith("KnotClassLoader")) {
			throw new IllegalStateException("Loaded by " + classLoader + ", not by KnotClassLoader");
		}

		Method addUrlFwd = classLoader.getClass().getMethod("addUrlFwd", URL.class);
		addUrlFwd.setAccessible(true);
		addUrlFwd.invoke(classLoader, new URL("memory", "", -1, "/", new ModResources()));

		Thread cleaner = new Thread(FieldStorage::clean, "Added fields cleaner");
		cleaner.setDaemon(true);
		cleaner.setPriority(Thread.MIN_PRIORITY);
		cleaner.start();
		if (Game.client() != null) LateRegistration.allow();
		isStarted = true;
	}

	/** The returned action restores everything, so that a broken mod does not affect the next ones. */
	private static Runnable snapshot() throws ReflectiveOperationException {
		Object storage = loaderField("entrypointStorage");
		Field entryMap = storage.getClass().getDeclaredField("entryMap");
		entryMap.setAccessible(true);
		Map<?, ?> entrypoints = (Map<?, ?>) entryMap.get(storage);
		return Rollback.snapshot(
				List.of((Map<?, ?>) loaderField("modMap"), (Map<?, ?>) loaderField("adapterMap"), entrypoints),
				List.of((List<?>) loaderField("mods"), mixinConfigs())
		);
	}

	private static Object loaderField(String name) throws ReflectiveOperationException {
		Field field = FabricLoaderImpl.class.getDeclaredField(name);
		field.setAccessible(true);
		return field.get(FabricLoaderImpl.INSTANCE);
	}

	/**
	 * Prepares new versions of game classes, {@link Redefinitions#applyRedefinitions} enables them.
	 *
	 * @param released - classes that have lost mixins of the replaced mods
	 */
	private static Set<Class<?>> applyMods(Map<ModCandidateImpl, Map<String, byte[]>> mods, Set<Class<?>> released) throws Throwable {
		Code code = new Code();
		mods.forEach((mod, files) -> sortClasses(mod, files, code));

		List<ClassNode> classes = code.classes().parallelStream().map(ClassTools::readClass).toList();
		classes.forEach(ModClasses::add);
		Set<Class<?>> changed = collectMixins(code.mixins());
		changed.addAll(withParents(released));
		addDependentTargets(changed);
		for (Map.Entry<ModCandidateImpl, Map<String, byte[]>> mod : mods.entrySet()) {
			String accessWidener = mod.getKey().getMetadata().getClassTweaker();
			if (accessWidener != null) applyAccessWidener(new String(mod.getValue().get(accessWidener), StandardCharsets.UTF_8));
		}

		List<Supplier<byte[]>> writers = classes.stream().map(node -> node.name).distinct()
				.sorted(Comparator.comparingInt(ClassTools::depth)) // parents before children
				.map(CodeRedirector::patchModClass).toList();
		byte[][] patched = writers.parallelStream().map(Supplier::get).toArray(byte[][]::new);
		for (byte[] bytecode : patched) loadClass(bytecode);
		System.out.println("[Injector] Loaded " + patched.length + " classes and " + code.mixins().size() + " mixins");

		rebuild(changed, code.configs());
		createBridge();
		openWrittenFields();
		if (AddedInterfaces.hasWrapped() || !overriddenJdkNames().isEmpty()) watchChangedClasses();
		if (AccessWideners.hasOpened()) deoptimizeReaders(new String[0]);
		for (Class<?> target : changed) exposeAgain(target);
		return changed;
	}

	/** Applies all known mixins and the new ones to the classes from the beginning. */
	private static void rebuild(Set<Class<?>> classes, Map<String, ConfigFile> newConfigs) throws Exception {
		classes.forEach(MethodOverrides::forgetOriginals);
		initMixins(newConfigs, classes);
		applyForcedOverrides(classes);
	}

	/**
	 * The game stops calling the mods: hooks of their mixins, listeners of events and layers of the HUD.
	 * What they have registered, like blocks, commands and keys, stays until the game is restarted.
	 *
	 * @param areBroken - otherwise the mods still get events about the world, to be ready for {@link #turnOn}
	 */
	public static void turnOff(Collection<String> mods, boolean areBroken) {
		synchronized (Environment.class) {
			switchHooks(mods, false);
			attempt(() -> Callbacks.turnOff(mods, areBroken));
			System.out.println("[Injector] Turned off " + mods);
		}
	}

	public static void turnOn(Collection<String> mods) {
		synchronized (Environment.class) {
			switchHooks(mods, true);
			attempt(() -> Callbacks.turnOn(mods));
			System.out.println("[Injector] Turned on " + mods);
		}
	}

	/** All classes change at the same moment. If anything goes wrong before it, nothing changes. */
	private static void switchHooks(Collection<String> mods, boolean areOn) {
		Runnable rollback = () -> {};
		try {
			collect();
			rollback = snapshot();
			Set<Class<?>> changed = MixinConfigs.switchHooks(mods, areOn);
			changed.addAll(withParents(changed));
			addDependentTargets(changed);
			rebuild(changed, Map.of());
			applyRedefinitions();
			forgetAddedMethods();
			for (Class<?> target : changed) expose(target);
		} catch (Throwable e) {
			rollback.run();
			attempt(() -> MixinConfigs.switchHooks(mods, !areOn));
			throw ClassTools.<RuntimeException>sneaky(e);
		} finally {
			discard();
		}
	}

	/** The classes and their parents with jumps to overrides that mixins have added to the classes. */
	private static Set<Class<?>> withParents(Set<Class<?>> classes) {
		Set<Class<?>> result = new HashSet<>(classes);
		for (Class<?> target : classes) {
			for (Class<?> parent : supertypes(target, new LinkedHashSet<>())) {
				if (parent.getClassLoader() == classLoader && hasJumps(parent)) result.add(parent);
			}
		}
		return result;
	}

	public static boolean isOwned(Object object, Collection<String> mods) {
		String mod = ModClasses.owner(object.getClass());
		return mod != null && mods.contains(mod);
	}

	/** The one of the mods whose code is the closest to the error, null if there is none. */
	public static String culprit(Throwable error, Collection<String> mods) {
		if (error.getCause() != null) {
			String culprit = culprit(error.getCause(), mods); // the cause is closer to the bug
			if (culprit != null) return culprit;
		}
		for (StackTraceElement call : error.getStackTrace()) {
			String mod = ModClasses.owner(call.getClassName());
			if (mod == null) mod = MixinConfigs.modOf(call.getMethodName());
			if (mod != null && mods.contains(mod)) return mod;
		}
		return null;
	}

	/** Rebuilding a class removes jumps to the overrides in its subclasses, so the subclasses are applied again. */
	public static void addDependentTargets(Set<Class<?>> changed) {
		Set<Class<?>> dependent = new HashSet<>();
		for (Class<?> target : MixinConfigs.targets()) {
			for (Class<?> parent : supertypes(target, new LinkedHashSet<>())) if (changed.contains(parent)) dependent.add(target);
		}
		changed.addAll(dependent);
	}
}
