package modinjector;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import modinjector.game.Registries;
import modinjector.mixin.ConstructorHooks;
import modinjector.mixin.Initializers;
import modinjector.mods.TypeNames;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.LanguageAdapter;
import net.fabricmc.loader.api.entrypoint.EntrypointContainer;
import net.fabricmc.loader.api.entrypoint.PreLaunchEntrypoint;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.ModContainerImpl;
import net.fabricmc.loader.impl.discovery.ModCandidateImpl;
import net.fabricmc.loader.impl.entrypoint.EntrypointStorage;
import net.fabricmc.loader.impl.metadata.EntrypointMetadata;

import static modinjector.Environment.classLoader;
import static modinjector.bytecode.Reflection.create;
import static modinjector.bytecode.Reflection.get;
import static modinjector.bytecode.Reflection.invoke;
import static modinjector.game.Assets.addAssets;

final class ModRegistry {

	/** Fabric forgets the mod, so that its new version can be registered. */
	static void remove(String id) throws ReflectiveOperationException {
		FabricLoaderImpl loader = FabricLoaderImpl.INSTANCE;
		Object removed = loader.getModContainer(id).orElseThrow();
		loader.getModsInternal().remove(removed);
		((Map<?, ?>) get(loader, "modMap")).values().removeIf(mod -> mod == removed); // it may have several names
		for (Object entrypoints : ((Map<?, ?>) get(get(loader, "entrypointStorage"), "entryMap")).values()) {
			for (Object entrypoint : List.copyOf((List<?>) entrypoints)) {
				if (invoke(entrypoint, "getModContainer") == removed) ((List<?>) entrypoints).remove(entrypoint);
			}
		}
	}

	/**
	 * Registers mods in Fabric, adds their resources and calls entrypoints.
	 *
	 * @return whether there are new blocks, items and so on
	 */
	static boolean register(Map<ModCandidateImpl, Map<String, byte[]>> mods) throws Throwable {
		FabricLoaderImpl loader = FabricLoaderImpl.INSTANCE;
		EntrypointStorage storage = (EntrypointStorage) get(loader, "entrypointStorage");
		@SuppressWarnings("unchecked")
		Map<String, LanguageAdapter> adapters = (Map<String, LanguageAdapter>) get(loader, "adapterMap");
		Class<?> entrypointClass = Class.forName("net.fabricmc.loader.impl.metadata.V1ModMetadata$EntrypointMetadataImpl");

		for (ModCandidateImpl mod : mods.keySet()) {
			for (Map.Entry<String, String> adapter : mod.getMetadata().getLanguageAdapterDefinitions().entrySet()) {
				Class<?> adapterClass = Class.forName(adapter.getValue(), true, classLoader);
				adapters.put(adapter.getKey(), (LanguageAdapter) adapterClass.getDeclaredConstructor().newInstance());
			}
		}
		for (ModCandidateImpl mod : mods.keySet()) {
			ModContainerImpl container = (ModContainerImpl) loader.getModContainer(mod.getId()).get();
			for (String key : mod.getMetadata().getEntrypointKeys()) {
				for (EntrypointMetadata entrypoint : mod.getMetadata().getEntrypoints(key)) {
					String[] value = entrypoint.getValue().split("::", 2);
					value[0] = TypeNames.current(value[0].replace('.', '/')).replace('/', '.');
					Object renamed = create(entrypointClass, entrypoint.getAdapter(), String.join("::", value));
					storage.add(container, key, (EntrypointMetadata) renamed, adapters);
				}
			}
		}

		addAssets(mods);
		Registries registries = Registries.open();
		Initializers.runTails();
		ConstructorHooks.runBootstraps(mods.keySet().stream().map(ModCandidateImpl::getId).toList());
		callEntrypoints(mods, "preLaunch", PreLaunchEntrypoint.class, PreLaunchEntrypoint::onPreLaunch);
		callEntrypoints(mods, "main", ModInitializer.class, ModInitializer::onInitialize);
		callEntrypoints(mods, "client", ClientModInitializer.class, ClientModInitializer::onInitializeClient);
		return registries.close();
	}

	/** Fabric does not start the game if an entrypoint fails, so the mod can't be used here either. */
	private static <T> void callEntrypoints(Map<ModCandidateImpl, Map<String, byte[]>> mods, String key, Class<T> type, Consumer<T> call) {
		if (mods.keySet().stream().allMatch(mod -> mod.getMetadata().getEntrypoints(key).isEmpty())) return;
		for (EntrypointContainer<T> container : FabricLoaderImpl.INSTANCE.getEntrypointContainers(key, type)) {
			String id = container.getProvider().getMetadata().getId();
			if (mods.keySet().stream().noneMatch(mod -> mod.getId().equals(id))) continue;
			try {
				call.accept(container.getEntrypoint());
			} catch (Throwable e) {
				throw new IllegalStateException("Entrypoint " + key + " of " + id + " failed", e);
			}
		}
	}
}
