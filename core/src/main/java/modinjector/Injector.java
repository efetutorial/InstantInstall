package modinjector;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import modinjector.bytecode.Redefinitions;
import modinjector.game.EventReplay;
import modinjector.game.ResourceReload;
import modinjector.mixin.AddedInterfaces;
import modinjector.mixin.FieldStorage;
import modinjector.mixin.MethodOverrides;
import modinjector.mixin.MixinConfigs;
import modinjector.mods.AccessWideners;
import modinjector.mods.ModClasses;
import modinjector.mods.ModReader.Code;
import modinjector.mods.ModResources;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.discovery.ModCandidateImpl;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;

import static modinjector.Environment.classLoader;
import static modinjector.Natives.deoptimizeReaders;
import static modinjector.bytecode.ClassTools.depth;
import static modinjector.bytecode.ClassTools.loadClasses;
import static modinjector.bytecode.ClassTools.readClass;
import static modinjector.bytecode.ClassTools.supertypes;
import static modinjector.bytecode.Redefinitions.applyRedefinitions;
import static modinjector.bytecode.Redefinitions.collect;
import static modinjector.bytecode.Redefinitions.discard;
import static modinjector.game.KeyMappings.redirectKeys;
import static modinjector.mixin.MethodOverrides.applyForcedOverrides;
import static modinjector.mixin.MethodOverrides.overriddenJdkNames;
import static modinjector.mixin.MixinApplier.delegate;
import static modinjector.mixin.MixinConfigs.collectMixins;
import static modinjector.mixin.MixinConfigs.initMixins;
import static modinjector.mixin.MixinConfigs.mixinConfigs;
import static modinjector.mods.AccessWideners.applyAccessWidener;
import static modinjector.mods.ModReader.checkDependencies;
import static modinjector.mods.ModReader.readMod;
import static modinjector.mods.ModReader.sortClasses;
import static modinjector.mods.ModRegistry.register;
import static modinjector.redirect.BridgeInstaller.createBridge;
import static modinjector.redirect.BridgeInstaller.patchesApplied;
import static modinjector.redirect.CodeRedirector.patchModClass;
import static modinjector.redirect.FinalFields.constantOwners;
import static modinjector.redirect.FinalFields.openWrittenFields;
import static modinjector.redirect.GameRewriter.watchChangedClasses;
import static modinjector.redirect.Linker.forgetAddedMethods;
import static modinjector.redirect.ReflectionPatcher.expose;
import static modinjector.redirect.ReflectionPatcher.exposeAgain;

public final class Injector {

	private static boolean isStarted;

	/**
	 * Loads mods that may need each other. The game notices nothing until {@link Redefinitions#applyRedefinitions}.
	 *
	 * @param jars - whole mods with their nested jars
	 * @return whether the mods work now, otherwise the game is not changed
	 */
	public static boolean load(List<byte[]> jars) {
		synchronized (Environment.class) {
			Runnable rollback = () -> {};
			Thread.currentThread().setContextClassLoader(Injector.class.getClassLoader()); // for ServiceLoader
			try {
				if (!isStarted) start();
				collect();
				rollback = snapshot();

				Map<ModCandidateImpl, Map<String, byte[]>> mods = new LinkedHashMap<>();
				for (byte[] jar : jars) readMod(jar, "injected mod", mods);
				if (mods.isEmpty()) {
					System.out.println("[Injector] Nothing to load");
					return false;
				}
				checkDependencies(mods.keySet());
				Method addMod = FabricLoaderImpl.class.getDeclaredMethod("addMod", ModCandidateImpl.class);
				addMod.setAccessible(true);
				for (ModCandidateImpl mod : mods.keySet()) addMod.invoke(FabricLoaderImpl.INSTANCE, mod); // mixin plugins already look for their mod
				Set<Class<?>> changed = applyMods(mods);
				EventReplay events = new EventReplay();
				boolean hasNewEntries = register(mods); // mixins are enabled last, otherwise the game would call them before the mod is ready
				applyRedefinitions();
				patchesApplied();
				for (Class<?> target : changed) expose(target);
				events.run();
				ResourceReload.run(mods, hasNewEntries);
				System.out.println("[Injector] Finished");
				return true;
			} catch (Throwable throwable) {
				System.out.println("[Injector] The mod is not loaded, the game is not changed");
				throwable.printStackTrace();
				rollback.run();
				return false;
			} finally {
				discard();
			}
		}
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
		isStarted = true;
	}

	/** The returned action restores everything, so that a broken mod does not affect the next ones. */
	private static Runnable snapshot() throws ReflectiveOperationException {
		return Rollback.snapshot(
				List.of((Map<?, ?>) loaderField("modMap")),
				List.of((List<?>) loaderField("mods"), mixinConfigs())
		);
	}

	private static Object loaderField(String name) throws ReflectiveOperationException {
		Field field = FabricLoaderImpl.class.getDeclaredField(name);
		field.setAccessible(true);
		return field.get(FabricLoaderImpl.INSTANCE);
	}

	/** Prepares new versions of game classes, {@link Redefinitions#applyRedefinitions} enables them. */
	public static Set<Class<?>> applyMods(Map<ModCandidateImpl, Map<String, byte[]>> mods) throws Throwable {
		Field delegate = classLoader.getClass().getDeclaredField("delegate");
		delegate.setAccessible(true);

		Code code = new Code();
		mods.forEach((mod, files) -> sortClasses(mod, files, code));

		for (byte[] bytecode : code.classes()) {
			ClassNode node = readClass(bytecode);
			redirectKeys(node);
			ModClasses.add(node);
		}
		Set<Class<?>> changed = collectMixins(code.mixins());
		addDependentTargets(changed);
		for (Map.Entry<ModCandidateImpl, Map<String, byte[]>> mod : mods.entrySet()) {
			String accessWidener = mod.getKey().getMetadata().getClassTweaker();
			if (accessWidener != null) applyAccessWidener(new String(mod.getValue().get(accessWidener), StandardCharsets.UTF_8));
		}

		List<byte[]> classes = code.classes();
		classes.sort(Comparator.comparingInt(bytecode -> depth(new ClassReader(bytecode).getClassName()))); // parents before children
		byte[][] patched = new byte[classes.size()][];
		for (int i = 0; i < patched.length; i++) patched[i] = patchModClass(readClass(classes.get(i)));
		loadClasses(patched, null);
		System.out.println("[Injector] Loaded " + patched.length + " classes and " + code.mixins().size() + " mixins");

		changed.forEach(MethodOverrides::forgetOriginals);
		forgetAddedMethods();
		initMixins(delegate.get(classLoader), code.configs(), changed);
		applyForcedOverrides(changed);
		createBridge();
		openWrittenFields();
		if (AddedInterfaces.hasWrapped() || !overriddenJdkNames().isEmpty() || !constantOwners().isEmpty()) watchChangedClasses();
		if (AccessWideners.hasOpened()) deoptimizeReaders(new String[0]);
		for (Class<?> target : changed) exposeAgain(target);
		return changed;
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
