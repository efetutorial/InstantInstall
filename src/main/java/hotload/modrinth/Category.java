package hotload.modrinth;

import java.util.Locale;

import net.minecraft.network.chat.Component;

/** Kinds of mods. Except the first one they have the names that Modrinth uses. */
public enum Category {

	ALL, OPTIMIZATION, ADVENTURE, WORLDGEN, MOBS, EQUIPMENT, MAGIC, TECHNOLOGY, DECORATION, STORAGE, FOOD, UTILITY;

	String id() {
		return name().toLowerCase(Locale.ROOT);
	}

	public Component label() {
		return Component.translatable("hotload.category." + id());
	}
}
