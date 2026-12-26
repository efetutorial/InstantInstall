package modinjector.game;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.discovery.ModCandidateImpl;

import static modinjector.bytecode.ClassTools.findClass;
import static modinjector.game.Game.create;
import static modinjector.game.Game.field;
import static modinjector.game.Game.get;
import static modinjector.game.Game.invoke;

public final class Assets {

	/**
	 * Reloading all resources would take seconds, so the mod is added to the packs that are already open. Textures and other files
	 * that the game reads on demand, as well as translations, appear at once; atlases, models and sounds need F3 + T.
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
			List<Object> opened = new ArrayList<>(((Stream<?>) invoke(manager, "listPacks")).collect(Collectors.toList()));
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
			String code = (String) invoke(invoke(client, "getLanguageManager"), "getSelected");
			List<String> codes = code.equals("en_us") ? Collections.singletonList(code) : Arrays.asList("en_us", code);
			Class<?> language = findClass("net/minecraft/locale/Language");
			Object isRightToLeft = invoke(invoke(language, "getInstance"), "isDefaultRightToLeft");
			invoke(language, "inject", invoke(findClass("net/minecraft/client/resources/language/ClientLanguage"), "loadFrom", manager, codes, isRightToLeft));
		} catch (Throwable e) {
			System.out.println("[Injector] Assets will appear after F3 + T: " + e);
		}
	}
}
