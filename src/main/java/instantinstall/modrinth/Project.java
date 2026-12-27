package instantinstall.modrinth;

import java.time.Instant;

import com.google.gson.annotations.SerializedName;

/**
 * Something on Modrinth or, with a version and maybe an icon, a file that is not known there.
 *
 * @param updated - null if it is local
 * @param color   - of the icon, null if it is unknown
 * @param cover   - address of a picture, only in search results and only if there is one
 * @param slug    - address on Modrinth, id of the mod if it is local
 */
public record Project(
		@SerializedName("project_type") Kind kind,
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

	/** Some projects are of several kinds, but Modrinth names only one of them. */
	Project as(Kind kind) {
		return new Project(kind, id, slug, title, author, description, downloads, updated, iconUrl, color, cover, version, icon);
	}

	/** Differs from the id, because a mod and a resource pack can be parts of one project. */
	public String key() {
		return kind + ":" + id;
	}

	public boolean isMod() {
		return kind == Kind.MOD;
	}

	public boolean isLocal() {
		return version != null;
	}
}
