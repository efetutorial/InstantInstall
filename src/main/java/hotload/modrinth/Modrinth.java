package hotload.modrinth;

import java.io.ByteArrayOutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandler;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.LongConsumer;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.loader.api.FabricLoader;

/** The API of Modrinth, see https://docs.modrinth.com/api. */
public final class Modrinth {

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
	public static CompletableFuture<List<Project>> search(String query, Sorting sorting) {
		String facets = gson.toJson(List.of(
				List.of("project_type:mod"),
				List.of("categories:fabric"),
				List.of("versions:" + GAME_VERSION),
				List.of("client_side:required", "client_side:optional")
		));
		String path = "search?limit=" + SEARCH_LIMIT + "&index=" + sorting.id() + "&query=" + encode(query) + "&facets=" + encode(facets);
		return get(path, new TypeToken<SearchResult>() {}).thenApply(SearchResult::hits);
	}

	public static CompletableFuture<List<Project>> projects(Collection<String> ids) {
		if (ids.isEmpty()) return CompletableFuture.completedFuture(List.of());
		return get("projects?ids=" + encode(gson.toJson(ids)), new TypeToken<>() {});
	}

	/** Versions for this version of the game, the newest one is first. */
	public static CompletableFuture<List<Version>> versions(Project project) {
		String filter = "?loaders=" + encode("[\"fabric\"]") + "&game_versions=" + encode(gson.toJson(List.of(GAME_VERSION)));
		return get("project/" + project.id() + "/version" + filter, new TypeToken<>() {});
	}

	/** Versions that the files with these hashes belong to. Files that Modrinth does not know are not in the result. */
	public static CompletableFuture<Map<String, Version>> versionsOf(Collection<String> sha512) {
		return post("version_files", Map.of("hashes", sha512, "algorithm", "sha512"), new TypeToken<>() {});
	}

	/** The newest versions for this version of the game, by the hash of the old file. */
	public static CompletableFuture<Map<String, Version>> updatesFor(Collection<String> sha512) {
		Object body = Map.of("hashes", sha512, "algorithm", "sha512", "loaders", List.of("fabric"), "game_versions", List.of(GAME_VERSION));
		return post("version_files/update", body, new TypeToken<>() {});
	}

	/** @param downloaded - gets the size of every part that has arrived */
	public static CompletableFuture<byte[]> download(String url, LongConsumer downloaded) {
		ByteArrayOutputStream content = new ByteArrayOutputStream();
		return send(request(url), BodyHandlers.ofByteArrayConsumer(part -> part.ifPresent(bytes -> {
			content.writeBytes(bytes);
			downloaded.accept(bytes.length);
		}))).thenApply(nothing -> content.toByteArray());
	}

	private static <T> CompletableFuture<T> get(String path, TypeToken<T> type) {
		return send(request(API + path), BodyHandlers.ofString()).thenApply(json -> gson.fromJson(json, type));
	}

	private static <T> CompletableFuture<T> post(String path, Object body, TypeToken<T> type) {
		HttpRequest.Builder request = request(API + path).header("Content-Type", "application/json").POST(BodyPublishers.ofString(gson.toJson(body)));
		return send(request, BodyHandlers.ofString()).thenApply(json -> gson.fromJson(json, type));
	}

	private static HttpRequest.Builder request(String url) {
		return HttpRequest.newBuilder(URI.create(url)).header("User-Agent", USER_AGENT).timeout(TIMEOUT);
	}

	private static <T> CompletableFuture<T> send(HttpRequest.Builder request, BodyHandler<T> handler) {
		return client.sendAsync(request.build(), handler).thenApply(response -> checked(response).body());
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
