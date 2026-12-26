package hotload;

import java.util.Locale;

import net.minecraft.network.chat.Component;

/** Orders of search results that Modrinth knows, with its names for them. */
enum Sorting {

	RELEVANCE, DOWNLOADS, FOLLOWS, NEWEST, UPDATED;

	String id() {
		return name().toLowerCase(Locale.ROOT);
	}

	Component label() {
		return Component.translatable("hotload.sorting." + id());
	}
}
