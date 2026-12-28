package instantinstall.install;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;

import instantinstall.settings.Setting;
import net.minecraft.client.Minecraft;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraft.world.level.storage.LevelStorageSource.LevelStorageAccess;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Backups of worlds that are made before a mod is loaded. */
final class Backups {

	private static final Logger logger = LoggerFactory.getLogger("Instant Install");

	private Backups() {}

	/**
	 * Makes the same file as the button of the game.
	 *
	 * @param world - the name of its folder
	 */
	static void make(String world) throws IOException {
		LevelStorageSource worlds = Minecraft.getInstance().getLevelSource();
		Path folder = worlds.getBackupPath();
		List<Path> old = ModsFolder.files(folder, "*.zip");
		try (LevelStorageAccess access = worlds.createAccess(world)) {
			access.makeWorldBackup();
		}
		if (!Setting.KEEP_ONE_BACKUP.isOn()) return;
		List<Path> made = ModsFolder.files(folder, "*.zip"); // the game does not tell the name
		made.removeAll(old);
		if (made.size() == 1) replaceLast(made.getFirst(), world);
	}

	/** The last backup stays until the new one is ready. Backups of the player have other names and are never replaced. */
	private static void replaceLast(Path backup, String world) {
		try {
			Files.move(backup, backup.resolveSibling(world + " (Instant Install).zip"), StandardCopyOption.REPLACE_EXISTING);
		} catch (IOException e) { // both stay, the world is safe
			logger.warn("Can't replace the last backup of {}: {}", world, e.toString());
		}
	}
}
