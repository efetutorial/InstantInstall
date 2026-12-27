package instantinstall.modrinth;

import java.time.Instant;

import com.google.gson.annotations.SerializedName;

/**
 * A mod on Modrinth or, with a version and maybe an icon, one that is known only from its own jar.
 *
 * @param updated - null if it is local
 * @param color   - of the icon, null if it is unknown
 * @param cover   - address of a picture, only in search results and only if the mod has one
 * @param slug    - address on Modrinth, id of the mod if it is local
 */
public record Project(
		@SerializedName(value = "project_id", alternate = "id") String id,
		String slug,
		String title,
		String author,
		String description,
		long downloads,
		@SerializedName(value = "date_modified", alternate = "updated") Instant updated,
		@SerializedName("icon_url") String iconUrl,
		Integer color,
		@SerializedName("featured_gallery") String cover,
		String version,
		byte[] icon
) {

	public boolean isLocal() {
		return version != null;
	}
}
