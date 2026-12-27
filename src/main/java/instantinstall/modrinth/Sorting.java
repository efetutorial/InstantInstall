package instantinstall.modrinth;

import java.util.Locale;

import net.minecraft.network.chat.Component;

/** Orders of search results that Modrinth knows, with its names for them. */
public enum Sorting {

	RELEVANCE, DOWNLOADS, FOLLOWS, NEWEST, UPDATED;

	String id() {
		return name().toLowerCase(Locale.ROOT);
	}

	public Component label() {
		return Component.translatable("instant-install.sorting." + id());
	}
}
