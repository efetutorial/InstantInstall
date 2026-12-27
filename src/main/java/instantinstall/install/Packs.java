package instantinstall.install;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.zip.ZipFile;

import instantinstall.modrinth.Kind;
import instantinstall.modrinth.Project;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.server.packs.repository.PackRepository;

/** Resource packs and shaders. The game can turn them on and off at any time. */
final class Packs {

	private static final Minecraft minecraft = Minecraft.getInstance();

	private Packs() {}

	static Path folder(Kind kind) {
		return kind == Kind.SHADER ? FabricLoader.getInstance().getGameDir().resolve("shaderpacks") : minecraft.getResourcePackDirectory();
	}

	static List<Path> files(Kind kind) throws IOException {
		return ModsFolder.files(folder(kind), "*.zip");
	}

	/** What is known about the pack without Modrinth. */
	static Project describe(Kind kind, Path file) throws IOException {
		String name = file.getFileName().toString();
		try (ZipFile zip = new ZipFile(file.toFile())) {
			return new Project(kind, "local:" + name, name, name.replace(".zip", ""), null, "", 0, null, null, null, null, "?", LocalMods.read(zip, "pack.png"));
		}
	}

	static boolean isOn(Kind kind, Path file) {
		return kind == Kind.SHADER ? Shaders.isOn(file.getFileName().toString()) : minecraft.getResourcePackRepository().getSelectedIds().contains(id(file));
	}

	static void turnOn(Kind kind, Path file) throws IOException {
		if (kind == Kind.SHADER) Shaders.turnOn(file.getFileName().toString());
		else select(packs -> packs.add(id(file))); // above all others
	}

	static void turnOff(Kind kind, Path file) throws IOException {
		if (!isOn(kind, file)) return;
		if (kind == Kind.SHADER) Shaders.turnOff();
		else select(packs -> packs.remove(id(file)));
	}

	/** The new file takes the place of the old one in the order of packs. */
	static void replace(Kind kind, Path old, Path file) throws IOException {
		if (isOn(kind, old)) {
			if (kind == Kind.SHADER) turnOn(kind, file);
			else select(packs -> packs.replaceAll(pack -> pack.equals(id(old)) ? id(file) : pack));
		}
		ModsFolder.delete(old);
	}

	private static void select(Consumer<List<String>> change) {
		PackRepository repository = minecraft.getResourcePackRepository();
		repository.reload(); // finds new files
		List<String> packs = new ArrayList<>(repository.getSelectedIds());
		change.accept(packs);
		repository.setSelected(packs);
		minecraft.options.updateResourcePacks(repository);
	}

	/** The game names packs of its folder like this. */
	private static String id(Path file) {
		return "file/" + file.getFileName();
	}
}
