package dev.phonepal;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** Talks to the friend server. Has no Minecraft imports, so it can be tested on its own. */
public final class SocialApi {
    public record Friend(String username, boolean online, String state, String address) {}
    public record Snapshot(List<Friend> friends, List<String> requests) {}

    public static final class ApiException extends RuntimeException {
        public final int status;
        public ApiException(int status, String message) { super(message); this.status = status; }
    }

    private static final Gson GSON = new Gson();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public CompletableFuture<JsonObject> post(String server, String path, String token, Map<String, ?> body) {
        HttpRequest request;
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(server.replaceAll("/+$", "") + "/" + path))
                    .timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body)));
            if (token != null && !token.isEmpty()) b.header("Authorization", "Bearer " + token);
            request = b.build();
        } catch (IllegalArgumentException e) {
            return CompletableFuture.failedFuture(new ApiException(0, "Bad server address"));
        }
        return http.sendAsync(request, HttpResponse.BodyHandlers.ofString()).thenApply(response -> {
            JsonObject json;
            try {
                json = GSON.fromJson(response.body(), JsonObject.class);
            } catch (RuntimeException e) {
                throw new ApiException(response.statusCode(), "Not a PhonePal server");
            }
            if (json == null) throw new ApiException(response.statusCode(), "Empty reply");
            if (response.statusCode() != 200) {
                String error = json.has("error") ? json.get("error").getAsString() : "Error " + response.statusCode();
                throw new ApiException(response.statusCode(), error);
            }
            return json;
        });
    }

    public static Snapshot snapshot(JsonObject json) {
        return GSON.fromJson(json, Snapshot.class);
    }
}
