package instantinstall.modrinth;

import java.util.List;

import com.google.gson.annotations.SerializedName;

/** What Modrinth tells about a mod only on its page. */
public record Details(
		String body,
		long followers,
		License license,
		List<String> categories,
		@SerializedName("source_url") String sourceUrl,
		@SerializedName("issues_url") String issuesUrl,
		List<Picture> gallery
) {

	public record License(String id) {}

	/** @param url - of a small copy */
	public record Picture(String url, @SerializedName("raw_url") String rawUrl, String title) {}
}
