package instantinstall.modrinth;

import java.util.List;
import java.util.Map;

import com.google.gson.annotations.SerializedName;

/** A version of a mod on Modrinth. */
public record Version(
		String id,
		@SerializedName("project_id") String projectId,
		@SerializedName("version_type") String type,
		List<File> files,
		List<Dependency> dependencies
) {

	public record File(String url, String filename, long size, boolean primary, Map<String, String> hashes) {}

	public record Dependency(@SerializedName("project_id") String projectId, @SerializedName("dependency_type") String type) {

		public boolean isRequired() {
			return projectId != null && type.equals("required");
		}
	}

	public boolean isRelease() {
		return type.equals("release");
	}

	/** The mod itself, other files are usually its sources. */
	public File file() {
		return files.stream().filter(File::primary).findFirst().orElse(files.getFirst());
	}
}
