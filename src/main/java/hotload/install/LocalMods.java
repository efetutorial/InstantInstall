package hotload.install;

import java.io.IOException;
import java.nio.file.Path;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import hotload.inspection.ModFile;
import hotload.modrinth.Project;
import net.fabricmc.loader.api.metadata.Person;
import net.fabricmc.loader.impl.metadata.LoaderModMetadata;
import net.minecraft.util.StringUtil;
import org.apache.commons.lang3.StringUtils;

/** Mods from the computer of the player. Their files can be broken or made to do harm. */
final class LocalMods {

	private static final int ICON_SIZE = 64; // the same as in the list
	private static final int MAX_ENTRY_SIZE = 8 * 1024 * 1024; // of metadata and icons, real ones are far below 1 MB
	private static final int MAX_TEXT_LENGTH = 200; // more than fits into a line of the list

	private LocalMods() {}

	/** What the jar says about its mod. */
	static Project describe(Path jar) throws IOException {
		try (ZipFile zip = new ZipFile(jar.toFile())) {
			LoaderModMetadata mod = readMetadata(zip);
			String authors = mod.getAuthors().stream().map(Person::getName).collect(Collectors.joining(", "));
			String icon = mod.getIconPath(ICON_SIZE).orElse(null);
			return new Project(
					"local:" + mod.getId(), mod.getId(), clean(mod.getName()), authors.isEmpty() ? null : clean(authors), clean(mod.getDescription()),
					0, null, clean(mod.getVersion().getFriendlyString()), icon == null ? null : read(zip, icon)
			);
		}
	}

	static LoaderModMetadata readMetadata(ZipFile zip) throws IOException {
		return ModFile.readMetadata(read(zip, "fabric.mod.json"), zip.getName());
	}

	/** @return null if there is no such file */
	private static byte[] read(ZipFile zip, String name) throws IOException {
		ZipEntry entry = zip.getEntry(name);
		return entry == null ? null : zip.getInputStream(entry).readNBytes(MAX_ENTRY_SIZE);
	}

	/** Without line breaks and formatting. */
	private static String clean(String text) {
		return StringUtils.abbreviate(StringUtil.filterText(text), MAX_TEXT_LENGTH);
	}
}
