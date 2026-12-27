package instantinstall.modrinth;

import java.util.List;
import java.util.Locale;

import com.google.gson.annotations.SerializedName;
import net.minecraft.network.chat.Component;

import static instantinstall.modrinth.Category.*;

/** What Modrinth has for players, with the names and the loaders that it uses. */
public enum Kind {

	@SerializedName("mod")
	MOD("fabric", ALL, OPTIMIZATION, ADVENTURE, WORLDGEN, MOBS, EQUIPMENT, MAGIC, TECHNOLOGY, DECORATION, STORAGE, FOOD, UTILITY),
	@SerializedName("resourcepack")
	RESOURCEPACK("minecraft", ALL, VANILLA_LIKE, REALISTIC, SIMPLISTIC, THEMED, TWEAKS, DECORATION, COMBAT, MODELS, GUI, AUDIO, UTILITY),
	@SerializedName("shader")
	SHADER("iris", ALL, VANILLA_LIKE, SEMI_REALISTIC, REALISTIC, FANTASY, CARTOON, CURSED, POTATO, LOW, MEDIUM, HIGH);

	private final String loader;
	private final List<Category> categories;

	Kind(String loader, Category... categories) {
		this.loader = loader;
		this.categories = List.of(categories);
	}

	String id() {
		return name().toLowerCase(Locale.ROOT);
	}

	String loader() {
		return loader;
	}

	public List<Category> categories() {
		return categories;
	}

	public Component label() {
		return Component.translatable("instant-install.kind." + id());
	}
}
