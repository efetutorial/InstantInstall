package instantinstall.screen;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Optional;

import net.minecraft.util.Util;

/** Addresses from Modrinth. Anybody can write them there. */
final class Links {

	private Links() {}

	/** Nothing if it is not a page on the web. */
	static Optional<URI> parse(String address) {
		try {
			return Optional.of(Util.parseAndValidateUntrustedUri(address));
		} catch (URISyntaxException e) {
			return Optional.empty();
		}
	}
}
