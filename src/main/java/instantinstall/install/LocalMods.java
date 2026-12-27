package instantinstall.install;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import instantinstall.inspection.ModFile;
import instantinstall.modrinth.Kind;
import instantinstall.modrinth.Project;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.Person;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import net.minecraft.client.Minecraft;
import net.minecraft.util.StringUtil;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Mods from the computer of the player. Their files can be broken or made to do harm. */
final class LocalMods {

	private static final int ICON_SIZE = 64; // the same as in the list
	private static final int MAX_ENTRY_SIZE = 8 * 1024 * 1024; // of metadata and icons, real ones are far below 1 MB
	private static final int MAX_TEXT_LENGTH = 200; // more than fits into a line of the list

	private static final Logger logger = LoggerFactory.getLogger("Instant Install");

	/** Files that the player has agreed to install, by the id of the project. They stay until they are installed. */
	private static final Map<String, ModFile> dropped = new ConcurrentHashMap<>();

	private LocalMods() {}

	/** @param agreed - gets the mods if the player wants to install them */
	static void ask(List<Path> jars, Consumer<List<Project>> agreed) {
		Map<Project, ModFile> mods = new LinkedHashMap<>();
		List<String> refused = new ArrayList<>();
		CompletableFuture.runAsync(() -> jars.forEach(jar -> read(jar, mods, refused))).thenRunAsync(() -> {
			if (!mods.isEmpty()) Dialogs.askAboutDropped(mods.keySet(), () -> {
				mods.forEach((project, file) -> dropped.put(project.id(), file));
				agreed.accept(List.copyOf(mods.keySet()));
			});
			if (!refused.isEmpty()) Dialogs.showRefused(refused);
		}, Minecraft.getInstance());
	}

	private static void read(Path jar, Map<Project, ModFile> mods, List<String> refused) {
		try {
			NativeCore.prepare(); // for the inspection of mods
			if (Files.size(jar) > ModFile.MAX_SIZE) throw new IOException("The file is too big");
			Project project = describe(jar);
			ModFile file = ModFile.read(project.slug() + ".jar", Files.readAllBytes(jar)); // its own name may be taken by another mod
			if (file.replacesGame()) throw new IOException("It has the id of the game or of Java");
			if (mods.keySet().stream().anyMatch(other -> other.key().equals(project.key()))) throw new IOException("It is another version of the same mod");
			mods.put(project, file);
		} catch (IOException | RuntimeException | LinkageError e) { // the last one is from the native library
			logger.warn("Can't install {}", jar, e);
			refused.add(jar.toFile().getName());
		}
	}

	/** The dropped file or the one in the mods folder. */
	static ModFile file(Project project) throws IOException {
		ModFile file = dropped.get(project.id());
		return file == null ? ModsFolder.read(Library.get(project).file()) : file;
	}

	static void forget(Project project) {
		dropped.remove(project.id());
	}

	static boolean isDropped(ModFile file) {
		return dropped.containsValue(file);
	}

	static List<ModFile> dropped(List<String> ids) {
		return dropped.values().stream().filter(file -> ids.stream().anyMatch(file::hasId)).toList();
	}

	static boolean isOtherVersionLoaded(Project project) {
		return FabricLoader.getInstance().getModContainer(project.slug())
				.filter(mod -> !mod.getMetadata().getVersion().getFriendlyString().equals(project.version())).isPresent();
	}

	/** What the jar says about its mod. */
	static Project describe(Path jar) throws IOException {
		try (ZipFile zip = new ZipFile(jar.toFile())) {
			LoaderModMetadata mod = readMetadata(zip);
			String authors = mod.getAuthors().stream().map(Person::getName).collect(Collectors.joining(", "));
			String icon = mod.getIconPath(ICON_SIZE).orElse(null);
			return new Project(
					Kind.MOD, "local:" + mod.getId(), mod.getId(), clean(mod.getName()), authors.isEmpty() ? null : clean(authors), clean(mod.getDescription()),
					0, null, null, null, null, clean(mod.getVersion().getFriendlyString()), icon == null ? null : read(zip, icon)
			);
		}
	}

	static LoaderModMetadata readMetadata(ZipFile zip) throws IOException {
		return ModFile.readMetadata(read(zip, "fabric.mod.json"), zip.getName());
	}

	/** @return null if there is no such file */
	static byte[] read(ZipFile zip, String name) throws IOException {
		ZipEntry entry = zip.getEntry(name);
		return entry == null ? null : zip.getInputStream(entry).readNBytes(MAX_ENTRY_SIZE);
	}

	/** Without line breaks and formatting. */
	private static String clean(String text) {
		return StringUtils.abbreviate(StringUtil.filterText(text), MAX_TEXT_LENGTH);
	}
}
