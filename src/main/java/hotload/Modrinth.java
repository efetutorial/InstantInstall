package hotload;

import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import com.google.gson.Gson;
import com.google.gson.annotations.SerializedName;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.loader.api.FabricLoader;

/** The API of Modrinth, see https://docs.modrinth.com/api. */
final class Modrinth {

	record Version(@SerializedName("version_type") String type, List<File> files, List<Dependency> dependencies) {

		boolean isRelease() {
			return type.equals("release");
		}

		File file() {
			return files.stream().filter(File::primary).findFirst().orElse(files.getFirst());
		}
	}

	record File(String url, String filename, boolean primary, Map<String, String> hashes) {}

	record Dependency(@SerializedName("project_id") String projectId, @SerializedName("dependency_type") String type) {

		boolean isRequired() {
			return projectId != null && type.equals("required");
		}
	}

	private record SearchResult(List<Project> hits) {}

	private static final String API = "https://api.modrinth.com/v2/";
	private static final int SEARCH_LIMIT = 50;
	private static final Duration TIMEOUT = Duration.ofSeconds(30);
	private static final String GAME_VERSION = versionOf("minecraft");
	private static final String USER_AGENT = "hotload/" + versionOf("hotload");

	private static final Gson gson = new Gson();
	private static final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(TIMEOUT).build();

	private Modrinth() {}

	/** Mods for this version of the game. */
	static CompletableFuture<List<Project>> search(String query, Sorting sorting) {
		String facets = gson.toJson(List.of(
				List.of("project_type:mod"),
				List.of("categories:fabric"),
				List.of("versions:" + GAME_VERSION),
				List.of("client_side:required", "client_side:optional")
		));
		String path = "search?limit=" + SEARCH_LIMIT + "&index=" + sorting.id() + "&query=" + encode(query) + "&facets=" + encode(facets);
		return get(path, new TypeToken<SearchResult>() {}).thenApply(SearchResult::hits);
	}

	static CompletableFuture<List<Project>> projects(Collection<String> ids) {
		if (ids.isEmpty()) return CompletableFuture.completedFuture(List.of());
		return get("projects?ids=" + encode(gson.toJson(ids)), new TypeToken<>() {});
	}

	/** Versions for this version of the game, the newest one is first. */
	static CompletableFuture<List<Version>> versions(Project project) {
		String filter = "?loaders=" + encode("[\"fabric\"]") + "&game_versions=" + encode(gson.toJson(List.of(GAME_VERSION)));
		return get("project/" + project.id() + "/version" + filter, new TypeToken<>() {});
	}

	static CompletableFuture<byte[]> download(String url) {
		return send(url, BodyHandlers.ofByteArray());
	}

	private static <T> CompletableFuture<T> get(String path, TypeToken<T> type) {
		return send(API + path, BodyHandlers.ofString()).thenApply(json -> gson.fromJson(json, type));
	}

	private static <T> CompletableFuture<T> send(String url, BodyHandler<T> handler) {
		HttpRequest request = HttpRequest.newBuilder(URI.create(url)).header("User-Agent", USER_AGENT).timeout(TIMEOUT).build();
		return client.sendAsync(request, handler).thenApply(response -> checked(response).body());
	}

	private static <T> HttpResponse<T> checked(HttpResponse<T> response) {
		if (response.statusCode() != HttpURLConnection.HTTP_OK) throw new IllegalStateException(response.uri() + " returned " + response.statusCode());
		return response;
	}

	private static String encode(String text) {
		return URLEncoder.encode(text, StandardCharsets.UTF_8);
	}

	private static String versionOf(String mod) {
		return FabricLoader.getInstance().getModContainer(mod).orElseThrow().getMetadata().getVersion().getFriendlyString();
	}
}
