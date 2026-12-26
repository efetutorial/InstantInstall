package hotload;

import com.google.gson.annotations.SerializedName;

/** A mod on Modrinth. */
record Project(
		@SerializedName(value = "project_id", alternate = "id") String id,
		String slug,
		String title,
		String author,
		String description,
		long downloads,
		@SerializedName("icon_url") String iconUrl
) {}
