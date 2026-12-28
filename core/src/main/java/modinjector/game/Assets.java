package modinjector.game;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import modinjector.Rollback;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.discovery.ModCandidateImpl;

import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.bytecode.Reflection.create;
import static modinjector.bytecode.Reflection.field;
import static modinjector.bytecode.Reflection.get;
import static modinjector.bytecode.Reflection.invoke;

public final class Assets {

	/**
	 * Reloading all resources takes seconds, so the mod is first added to the packs that are already open. Textures and other files
	 * that the game reads on demand, as well as translations, appear at once. {@link ResourceReload} does the rest, like models and sounds.
	 */
	public static void addAssets(Map<ModCandidateImpl, Map<String, byte[]>> mods) {
		List<ModCandidateImpl> added = new ArrayList<>();
		mods.forEach((mod, files) -> {
			if (files.keySet().stream().anyMatch(name -> name.startsWith("assets/"))) added.add(mod);
		});
		if (added.isEmpty()) return;

		try {
			String packs = "net/minecraft/server/packs/";
			Object client = Game.client(), manager = invoke(client, "getResourceManager");
			Object resources = get(manager, "resources");
			Rollback.add(() -> Game.attempt(() -> field(manager.getClass(), "resources").set(manager, resources)));
			List<Object> opened = new ArrayList<>(((Stream<?>) invoke(manager, "listPacks")).toList());
			for (ModCandidateImpl mod : added) {
				Object title = invoke(findClass("net/minecraft/network/chat/Component"), "literal", mod.getMetadata().getName());
				Object source = get(findClass(packs + "repository/PackSource"), "BUILT_IN");
				Object location = create(findClass(packs + "PackLocationInfo"), mod.getId(), title, source, Optional.empty());
				Path root = FabricLoaderImpl.INSTANCE.getModContainer(mod.getId()).get().getRootPaths().get(0);
				opened.add(create(findClass(packs + "PathPackResources"), location, root));
			}
			Object type = get(findClass(packs + "PackType"), "CLIENT_RESOURCES");
			field(manager.getClass(), "resources").set(manager, create(findClass(packs + "resources/MultiPackResourceManager"), type, opened));

			if (added.stream().noneMatch(mod -> mods.get(mod).keySet().stream().anyMatch(name -> name.matches("assets/[^/]+/lang/.*")))) return;
			Class<?> language = findClass("net/minecraft/locale/Language");
			Object current = invoke(language, "getInstance");
			Rollback.add(() -> Game.attempt(() -> invoke(language, "inject", current)));
			reloadLanguage();
		} catch (Throwable e) {
			System.out.println("[Injector] Assets will appear after F3 + T: " + e);
		}
	}

	/** Whether mixins changed the classes that build or hold translations, so the old instance has to be replaced after redefinition. */
	public static boolean needsLanguageReload(Set<Class<?>> changed) {
		try {
			return changed.contains(findClass("net/minecraft/locale/Language"))
					|| changed.contains(findClass("net/minecraft/client/resources/language/ClientLanguage"));
		} catch (ClassNotFoundException e) {
			return false;
		}
	}

	public static void reloadLanguage() throws ReflectiveOperationException {
		Object client = Game.client(), manager = invoke(client, "getResourceManager");
		String code = (String) invoke(invoke(client, "getLanguageManager"), "getSelected");
		List<String> codes = code.equals("en_us") ? List.of(code) : List.of("en_us", code);
		Class<?> language = findClass("net/minecraft/locale/Language");
		Object current = invoke(language, "getInstance"), isRightToLeft = invoke(current, "isDefaultRightToLeft");
		invoke(language, "inject", invoke(findClass("net/minecraft/client/resources/language/ClientLanguage"), "loadFrom", manager, codes, isRightToLeft));
	}
}
