package hotload.install;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

import hotload.inspection.ModFile;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModOrigin;

/** Jars that Fabric loads at startup. */
final class ModsFolder {

	private static final Path FOLDER = FabricLoader.getInstance().getGameDir().resolve("mods");

	private ModsFolder() {}

	/** Replaces other versions of the same mods. */
	static void save(List<ModFile> files) throws IOException {
		Files.createDirectories(FOLDER);
		for (ModFile file : files) {
			Path target = FOLDER.resolve(Path.of(file.name()).getFileName()); // the name comes from the network, it must not leave the folder
			Path unfinished = Files.createTempFile(FOLDER, file.id(), ".part"); // Fabric must not find half of a jar
			Files.write(unfinished, file.content());
			for (Path jar : jarsOf(file.id())) if (!jar.equals(target)) Files.deleteIfExists(jar);
			Files.move(unfinished, target, StandardCopyOption.REPLACE_EXISTING);
		}
	}

	/** Jars of a loaded mod in the folder, none if it is inside of another mod. */
	private static List<Path> jarsOf(String id) {
		return FabricLoader.getInstance().getModContainer(id).map(mod -> mod.getOrigin())
				.filter(origin -> origin.getKind() == ModOrigin.Kind.PATH).map(ModOrigin::getPaths).orElse(List.of())
				.stream().filter(jar -> jar.startsWith(FOLDER)).toList();
	}
}
