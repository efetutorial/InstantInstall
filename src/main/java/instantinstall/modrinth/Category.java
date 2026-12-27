package instantinstall.modrinth;

import java.util.Locale;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

/** Except the first one they have the names that Modrinth uses. */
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
	UTILITY("item/spyglass"),

	VANILLA_LIKE("block/grass_block_side"),
	REALISTIC("item/ender_eye"),
	SIMPLISTIC("item/paper"),
	THEMED("item/pumpkin_pie"),
	TWEAKS("item/redstone"),
	COMBAT("item/diamond_sword"),
	MODELS("item/armor_stand"),
	GUI("item/item_frame"),
	AUDIO("item/music_disc_cat"),

	SEMI_REALISTIC("item/ender_pearl"),
	FANTASY("item/amethyst_shard"),
	CARTOON("item/pink_dye"),
	CURSED("item/rotten_flesh"),
	POTATO("item/potato"),
	LOW("item/feather"),
	MEDIUM("item/iron_ingot"),
	HIGH("item/blaze_powder");

	private final ResourceLocation icon;

	/** @param icon - a texture of the game */
	Category(String icon) {
		this.icon = ResourceLocation.withDefaultNamespace("textures/" + icon + ".png");
	}

	String id() {
		return name().toLowerCase(Locale.ROOT).replace('_', '-');
	}

	public ResourceLocation icon() {
		return icon;
	}

	public Component label() {
		return Component.translatable("instant-install.category." + id());
	}
}
