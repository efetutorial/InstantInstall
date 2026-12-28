package modinjector;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import modinjector.bytecode.ClassTools;
import modinjector.bytecode.Redefinitions;
import modinjector.game.Assets;
import modinjector.game.Callbacks;
import modinjector.game.EntityAttributes;
import modinjector.game.EventReplay;
import modinjector.game.Game;
import modinjector.game.LateRegistration;
import modinjector.game.ResourceReload;
import modinjector.game.SoundRestart;
import modinjector.mixin.AddedInterfaces;
import modinjector.mixin.BuiltClasses;
import modinjector.mixin.ConstructorHooks;
import modinjector.mixin.FieldCarriers;
import modinjector.mixin.FieldStorage;
import modinjector.mixin.Hooks;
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
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.launch.GlobalProperties;
import org.spongepowered.asm.mixin.Mixins;

import static modinjector.Environment.classLoader;
import static modinjector.ModRegistry.register;
import static modinjector.Natives.deoptimizeReaders;
import static modinjector.bytecode.ClassTools.loadClass;
import static modinjector.bytecode.ClassTools.supertypes;
import static modinjector.bytecode.Redefinitions.applyNow;
import static modinjector.bytecode.Redefinitions.applyRedefinitions;
import static modinjector.bytecode.Redefinitions.applyToMods;
import static modinjector.bytecode.Redefinitions.collect;
import static modinjector.bytecode.Redefinitions.discard;
import static modinjector.bytecode.Redefinitions.runAfterChange;
import static modinjector.bytecode.Reflection.field;
import static modinjector.bytecode.Reflection.get;
import static modinjector.bytecode.Reflection.invoke;
import static modinjector.game.Game.attempt;
import static modinjector.mixin.MethodOverrides.applyForcedOverrides;
import static modinjector.mixin.MethodOverrides.hasJumps;
import static modinjector.mixin.MethodOverrides.overriddenJdkNames;
import static modinjector.mixin.MixinConfigs.collectDeferred;
import static modinjector.mixin.MixinConfigs.collectMixins;
import static modinjector.mixin.MixinConfigs.initMixins;
import static modinjector.mixin.MixinConfigs.mixinConfigs;
import static modinjector.mods.ModReader.readMods;
import static modinjector.mods.ModReader.sortClasses;
import static modinjector.redirect.AccessWideners.applyAccessWidener;
import static modinjector.redirect.BridgeInstaller.createBridge;
import static modinjector.redirect.BridgeInstaller.patchClassLoader;
import static modinjector.redirect.BridgeInstaller.patchesApplied;
import static modinjector.redirect.FinalFields.openWrittenFields;
import static modinjector.redirect.GameRewriter.watchChangedClasses;
import static modinjector.redirect.Linker.forgetAddedMethods;
import static modinjector.redirect.ReflectionPatcher.expose;
import static modinjector.redirect.ReflectionPatcher.exposeAgain;

public final class Injector {

	private static boolean isStarted;
	/** Classes that support mods that are not installed. */
	private static final List<byte[]> skipped = Rollback.list();

	/**
	 * Loads mods that may need each other. The game notices nothing until {@link Redefinitions#applyRedefinitions}.
	 *
	 * @param jars - whole mods with their nested jars
	 * @param replaced - ids of loaded mods, the last jar is their new version. Empty if all mods are new
	 * @return whether the mods work now, otherwise the game is not changed
	 */
	public static boolean load(List<byte[]> jars, Set<String> replaced) {
		synchronized (Environment.class) {
			Runnable rollback = () -> {};
			Set<String> ids = new HashSet<>();
			try {
				if (!isStarted) start();
				BuiltClasses.forget();
				collect();
				rollback = snapshot();
				attempt(LateRegistration::rememberKeys);
				String folder = ClassRenamer.nextFolder();
				for (String mod : replaced) ModRegistry.remove(mod);

				List<byte[]> prepared = new ArrayList<>(jars.size());
				for (byte[] jar : jars) {
					boolean isUpdate = !replaced.isEmpty() && jar == jars.get(jars.size() - 1);
					prepared.add(isUpdate ? ClassRenamer.rename(jar, folder) : jar);
				}
				Map<ModCandidateImpl, Map<String, byte[]>> mods = readMods(prepared);
				if (mods.isEmpty()) throw new IllegalStateException("Nothing to load");
				for (ModCandidateImpl mod : mods.keySet()) ids.add(mod.getId());
				Callbacks.hold(ids.stream().filter(id -> !replaced.contains(id)).toList()); // the old versions go on
				for (ModCandidateImpl mod : mods.keySet()) invoke(FabricLoaderImpl.INSTANCE, "addMod", mod); // mixin plugins already look for their mod
				Set<Class<?>> changed = applyMods(mods, replaced);
				applyToMods();
				EventReplay events = new EventReplay();
				int oldListeners = ResourceReload.listenerCount();
				boolean hasNewEntries = register(mods); // mixins are enabled last, otherwise the game would call them before the mod is ready
				ConstructorHooks.run(ids);
				runAfterChange(ResourceReload::expect);
				if (Assets.needsLanguageReload(changed)) runAfterChange(Assets::reloadLanguage);
				if (EntityAttributes.needsRefresh(ids, changed)) runAfterChange(EntityAttributes::refresh);
				applyRedefinitions();
				ModClasses.activate(replaced, folder);
				attempt(() -> Callbacks.turnOn(ids));
				attempt(() -> catchUp(ids, changed, events));
				attempt(() -> ResourceReload.run(mods, changed, hasNewEntries, oldListeners));
				System.out.println("[Injector] Finished");
				return true;
			} catch (Throwable throwable) {
				System.out.println("[Injector] The mod is not loaded, the game is not changed");
				throwable.printStackTrace();
				discard();
				rollback.run();
				ids.removeAll(replaced); // the old versions go on, listeners of the new ones don't work yet
				attempt(() -> Callbacks.turnOff(ids, true)); // entrypoints may have added some
				return false;
			} finally {
				discard();
			}
		}
	}

	/** The mods work already, here they get what they have missed since the start of the game. An error can't undo the loading anymore. */
	private static void catchUp(Set<String> ids, Set<Class<?>> changed, EventReplay events) throws ReflectiveOperationException {
		patchesApplied();
		forgetAddedMethods();
		for (Class<?> target : changed) expose(target);
		Object client = Game.client();
		((Executor) client).execute(() -> attempt(() -> SoundRestart.run(client, ids)));
		events.run();
	}

	private static void start() throws Throwable {
		if (!classLoader.getClass().getName().endsWith("KnotClassLoader")) {
			throw new IllegalStateException("Loaded by " + classLoader + ", not by KnotClassLoader");
		}

		invoke(classLoader, "addUrlFwd", new URL("memory", "", -1, "/", new ModResources()));

		Object processor = MixinConfigs.mixinProcessor();
		field(processor.getClass(), "configs").set(processor, new CopyOnWriteArrayList<>(mixinConfigs())); // other threads load classes meanwhile
		GlobalProperties.put((GlobalProperties.Keys) get(Mixins.class, "CONFIGS_KEY"), new CopyOnWriteArraySet<>(Mixins.getConfigs()));
		field(FabricLoaderImpl.class, "mods").set(FabricLoaderImpl.INSTANCE, new CopyOnWriteArrayList<>(FabricLoaderImpl.INSTANCE.getAllMods())); // and look at mods

		collect(); // each change stops the game
		LateRegistration.allow();
		Callbacks.prepare();
		patchClassLoader();
		applyNow();
		Thread cleaner = new Thread(FieldStorage::clean, "Added fields cleaner");
		cleaner.setDaemon(true);
		cleaner.setPriority(Thread.MIN_PRIORITY);
		cleaner.start();
		isStarted = true;
	}

	/** The returned action restores everything, so that a broken mod does not affect the next ones. */
	private static Runnable snapshot() throws ReflectiveOperationException {
		FabricLoaderImpl loader = FabricLoaderImpl.INSTANCE;
		Map<?, ?> entrypoints = (Map<?, ?>) get(get(loader, "entrypointStorage"), "entryMap");
		return Rollback.snapshot(
				List.of((Map<?, ?>) get(loader, "modMap"), (Map<?, ?>) get(loader, "adapterMap"), entrypoints),
				List.of((List<?>) get(loader, "mods"), mixinConfigs())
		);
	}

	/** Prepares new versions of game classes, {@link Redefinitions#applyRedefinitions} enables them. */
	private static Set<Class<?>> applyMods(Map<ModCandidateImpl, Map<String, byte[]>> mods, Set<String> replaced) throws Throwable {
		Code code = new Code();
		mods.forEach((mod, files) -> sortClasses(mod, files, code));

		List<ClassNode> classes = code.classes().parallelStream().map(ClassTools::readClass).toList();
		classes.forEach(ModClasses::add);
		Set<String> newClasses = classes.stream().map(node -> node.name).collect(Collectors.toSet());
		Set<String> deferred = new LinkedHashSet<>();
		Set<Class<?>> changed = collectMixins(code.mixins(), newClasses, deferred);
		changed.addAll(MixinConfigs.removeMixins(replaced));
		for (Map.Entry<ModCandidateImpl, Map<String, byte[]>> mod : mods.entrySet()) {
			String accessWidener = mod.getKey().getMetadata().getClassTweaker();
			if (accessWidener != null) applyAccessWidener(new String(mod.getValue().get(accessWidener), StandardCharsets.UTF_8));
		}

		List<Supplier<byte[]>> writers = classes.stream().map(node -> node.name).distinct()
				.sorted(Comparator.comparingInt(ClassTools::depth)) // parents before children
				.map(CodeRedirector::patchModClass).toList();
		byte[][] patched = writers.parallelStream().map(Supplier::get).toArray(byte[][]::new);
		List<byte[]> unloaded = new ArrayList<>(List.of(patched));
		unloaded.addAll(skipped); // the mod that they support may be here now
		skipped.clear();
		for (byte[] bytecode : unloaded) if (loadClass(bytecode) == null) skipped.add(bytecode);
		System.out.println("[Injector] Loaded " + patched.length + " classes and " + code.mixins().size() + " mixins");
		collectDeferred(deferred, changed);
		addDependentTargets(changed);

		rebuild(changed, code.configs());
		createBridge();
		openWrittenFields();
		FieldCarriers.create();
		if (AddedInterfaces.hasWrapped() || !overriddenJdkNames().isEmpty() || !FieldCarriers.replaced().isEmpty()) watchChangedClasses();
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
	 */
	public static void turnOffBroken(Collection<String> mods) {
		synchronized (Environment.class) {
			switchHooks(mods, Hooks.NONE, Set.of());
			attempt(() -> Callbacks.turnOff(mods, true));
			System.out.println("[Injector] Turned off " + mods);
		}
	}

	/** Mods that go off are ready to come back: they still get events about the world. */
	public static void switchMods(Collection<String> off, Collection<String> on) {
		synchronized (Environment.class) {
			switchHooks(off, Hooks.IN_CONSTRUCTORS, on);
			attempt(() -> Callbacks.turnOff(off, false));
			attempt(() -> Callbacks.turnOn(on));
			System.out.println("[Injector] Turned off " + off + ", turned on " + on);
		}
	}

	/** All classes change at the same moment. If anything goes wrong before it, nothing changes. */
	private static void switchHooks(Collection<String> off, Hooks kept, Collection<String> on) {
		Runnable rollback = () -> {}, restoreBefore = BuiltClasses.snapshot();
		try {
			collect();
			rollback = snapshot();
			Map<ClassNode, List<MethodNode>> before = MixinConfigs.changedMixins();
			Set<Class<?>> changed = MixinConfigs.switchHooks(off, kept);
			changed.addAll(MixinConfigs.switchHooks(on, Hooks.ALL));
			addDependentTargets(changed);
			Map<ClassNode, List<MethodNode>> after = MixinConfigs.changedMixins();
			Redefinitions.runAfterChange(() -> ResourceReload.redraw(changed));
			BuiltClasses.change(before, after, restoreBefore, () -> rebuild(changed, Map.of()));
			forgetAddedMethods();
			for (Class<?> target : changed) expose(target);
		} catch (Throwable e) {
			restoreBefore.run();
			rollback.run();
			attempt(() -> MixinConfigs.switchHooks(off, Hooks.ALL));
			attempt(() -> MixinConfigs.switchHooks(on, kept));
			throw ClassTools.<RuntimeException>sneaky(e);
		} finally {
			discard();
		}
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
		for (Class<?> target : Set.copyOf(changed)) {
			for (Class<?> parent : supertypes(target, new LinkedHashSet<>())) {
				if (parent.getClassLoader() == classLoader && hasJumps(parent)) changed.add(parent);
			}
		}
		Set<Class<?>> dependent = new HashSet<>();
		for (Class<?> target : MixinConfigs.targets()) {
			for (Class<?> parent : supertypes(target, new LinkedHashSet<>())) if (changed.contains(parent)) dependent.add(target);
		}
		changed.addAll(dependent);
	}
}
