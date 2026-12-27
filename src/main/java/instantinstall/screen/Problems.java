package instantinstall.screen;

import java.io.IOException;
import java.util.concurrent.CompletionException;

import net.minecraft.network.chat.Component;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Failed requests to Modrinth. */
final class Problems {

	private static final Logger logger = LoggerFactory.getLogger("Instant Install");

	private Problems() {}

	/** Writes the error to the log and returns what the player has to know about it. */
	static Component describe(Throwable error) {
		logger.warn("Can't show what is on Modrinth", error);
		Throwable cause = error instanceof CompletionException ? error.getCause() : error;
		return Component.translatable(cause instanceof IOException ? "instant-install.offline" : "instant-install.problem");
	}
}
