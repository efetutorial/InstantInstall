package instantinstall.modrinth;

import java.util.Locale;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/** Kinds of mods. Except the first one they have the names that Modrinth uses. */
public enum Category {

	ALL("item/nether_star"),
	OPTIMIZATION("item/firework_rocket"),
	ADVENTURE("item/filled_map"),
	WORLDGEN("block/oak_sapling"),
	MOBS("item/bone"),
	EQUIPMENT("item/diamond_sword"),
	MAGIC("item/enchanted_book"),
	TECHNOLOGY("item/repeater"),
	DECORATION("item/painting"),
	STORAGE("item/chest_minecart"),
	FOOD("item/cake"),
	UTILITY("item/spyglass");

	private final ResourceLocation icon;

	/** @param icon - a texture of the game */
	Category(String icon) {
		this.icon = ResourceLocation.withDefaultNamespace("textures/" + icon + ".png");
	}

	String id() {
		return name().toLowerCase(Locale.ROOT);
	}

	public ResourceLocation icon() {
		return icon;
	}

	public Component label() {
		return Component.translatable("instant-install.category." + id());
	}
}
