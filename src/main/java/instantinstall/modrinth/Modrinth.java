package instantinstall.modrinth;

import java.io.IOException;
import java.io.UncheckedIOException;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonDeserializer;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.loader.api.FabricLoader;

/** The API of Modrinth, see https://docs.modrinth.com/api. */
public final class Modrinth {

	private record SearchResult(List<Project> hits) {}

	private record Member(User user) {

		private record User(String username) {}
	}

	private static final String API = "https://api.modrinth.com/v2/";
	private static final int PAGE_SIZE = 50;
	private static final int MAX_PICTURE_SIZE = 10 * 1024 * 1024; // Modrinth accepts pictures up to 5 MB, other sites have larger ones
	private static final Duration TIMEOUT = Duration.ofSeconds(30);
	private static final Duration DOWNLOAD_TIMEOUT = Duration.ofMinutes(10); // of a whole file on a slow connection
	private static final String GAME_VERSION = versionOf("minecraft");
	private static final String USER_AGENT = "instant-install/" + versionOf("instant-install");

	private static final Gson gson = new GsonBuilder()
			.registerTypeAdapter(Instant.class, (JsonDeserializer<Instant>) (json, type, context) -> Instant.parse(json.getAsString())).create();
	private static final HttpClient client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(TIMEOUT).build();

	private Modrinth() {}

	/**
	 * One page of what fits this version of the game. Libraries are only for other mods, so they are found only by their names.
	 *
	 * @param offset - number of the results before the page. After the last one the page is empty
	 */
	public static CompletableFuture<List<Project>> search(String query, Kind kind, Category category, Sorting sorting, int offset) {
		List<List<String>> facets = new ArrayList<>(List.of(List.of("project_type:" + kind.id()), List.of("versions:" + GAME_VERSION)));
		if (kind != Kind.RESOURCEPACK) facets.add(List.of("categories:" + kind.loader()));
		if (kind == Kind.MOD) facets.add(List.of("client_side:required", "client_side:optional"));
		if (category != Category.ALL) facets.add(List.of("categories:" + category.id()));
		else if (query.isBlank()) facets.add(List.of("categories!=library"));
		String path = "search?limit=" + PAGE_SIZE + "&offset=" + offset + "&index=" + sorting.id() + "&query=" + encode(query) + "&facets=" + encode(gson.toJson(facets));
		return get(path, new TypeToken<SearchResult>() {}).thenApply(result -> as(kind, result.hits()));
	}

	public static CompletableFuture<List<Project>> projects(Collection<String> ids, Kind kind) {
		return projects(ids).thenApply(projects -> as(kind, projects));
	}

	private static List<Project> as(Kind kind, List<Project> projects) {
		return projects.stream().map(project -> project.as(kind)).toList();
	}

	public static CompletableFuture<List<Project>> projects(Collection<String> ids) {
		if (ids.isEmpty()) return CompletableFuture.completedFuture(List.of());
		return get("projects?ids=" + encode(gson.toJson(ids)), new TypeToken<>() {});
	}

	public static CompletableFuture<Details> details(Project project) {
		return get("project/" + project.id(), new TypeToken<>() {});
	}

	/** Names of the people who make the mod. */
	public static CompletableFuture<List<String>> authors(Project project) {
		return get("project/" + project.id() + "/members", new TypeToken<List<Member>>() {})
				.thenApply(members -> members.stream().map(member -> member.user().username()).toList());
	}

	/** Versions for this version of the game, the newest one is first. */
	public static CompletableFuture<List<Version>> versions(Project project) {
		String filter = "?loaders=" + encode(gson.toJson(List.of(project.kind().loader()))) + "&game_versions=" + encode(gson.toJson(List.of(GAME_VERSION)));
		return get("project/" + project.id() + "/version" + filter, new TypeToken<>() {});
	}

	/** Versions that the files with these hashes belong to. Files that Modrinth does not know are not in the result. */
	public static CompletableFuture<Map<String, Version>> versionsOf(Collection<String> sha512) {
		return post("version_files", Map.of("hashes", sha512, "algorithm", "sha512"), new TypeToken<>() {});
	}

	/** The newest versions for this version of the game, by the hash of the old file. */
	public static CompletableFuture<Map<String, Version>> updatesFor(Collection<String> sha512, Kind kind) {
		Object body = Map.of("hashes", sha512, "algorithm", "sha512", "loaders", List.of(kind.loader()), "game_versions", List.of(GAME_VERSION));
		return post("version_files/update", body, new TypeToken<>() {});
	}

	/** @param part - gets every part that has arrived */
	public static CompletableFuture<Void> download(String url, Consumer<byte[]> part) {
		return send(request(url), BodyHandlers.ofByteArrayConsumer(bytes -> bytes.ifPresent(part)), DOWNLOAD_TIMEOUT);
	}

	/** The file can be on any site. If it is too large, only its beginning comes. */
	public static CompletableFuture<byte[]> picture(URI address) {
		return send(request(address), BodyHandlers.ofInputStream(), TIMEOUT).thenApplyAsync(body -> {
			try (body) {
				return body.readNBytes(MAX_PICTURE_SIZE);
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});
	}

	private static <T> CompletableFuture<T> get(String path, TypeToken<T> type) {
		return send(request(API + path), BodyHandlers.ofString(), TIMEOUT).thenApply(json -> gson.fromJson(json, type));
	}

	private static <T> CompletableFuture<T> post(String path, Object body, TypeToken<T> type) {
		HttpRequest.Builder request = request(API + path).header("Content-Type", "application/json").POST(BodyPublishers.ofString(gson.toJson(body)));
		return send(request, BodyHandlers.ofString(), TIMEOUT).thenApply(json -> gson.fromJson(json, type));
	}

	private static HttpRequest.Builder request(String url) {
		return request(URI.create(url));
	}

	private static HttpRequest.Builder request(URI address) {
		return HttpRequest.newBuilder(address).header("User-Agent", USER_AGENT).timeout(TIMEOUT);
	}

	/** @param timeout - for the whole answer, the one of the request ends with the headers */
	private static <T> CompletableFuture<T> send(HttpRequest.Builder request, BodyHandler<T> handler, Duration timeout) {
		return client.sendAsync(request.build(), handler).orTimeout(timeout.toSeconds(), TimeUnit.SECONDS).thenApply(response -> checked(response).body());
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
