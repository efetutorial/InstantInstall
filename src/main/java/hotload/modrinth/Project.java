package hotload.modrinth;

import com.google.gson.annotations.SerializedName;

/**
 * A mod on Modrinth or, with a version and maybe an icon, one that is known only from its own jar.
 *
 * @param slug - address on Modrinth, id of the mod if it is local
 */
public record Project(
		@SerializedName(value = "project_id", alternate = "id") String id,
		String slug,
		String title,
		String author,
		String description,
		long downloads,
		@SerializedName("icon_url") String iconUrl,
		String version,
		byte[] icon
) {

	public boolean isLocal() {
		return version != null;
	}
}
