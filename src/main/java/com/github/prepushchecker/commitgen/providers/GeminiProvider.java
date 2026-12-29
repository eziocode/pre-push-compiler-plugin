package com.github.prepushchecker.commitgen.providers;

import com.github.prepushchecker.commitgen.AiOutputSanitizer;
import com.github.prepushchecker.commitgen.AiRequest;
import com.github.prepushchecker.commitgen.CommitMessageProvider;
import com.github.prepushchecker.commitgen.CommitMessageSettings;
import com.github.prepushchecker.commitgen.JsonUtil;
import org.jetbrains.annotations.NotNull;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * Sends requests to the Google Gemini generateContent API.
 * Requires a Gemini API key stored in PasswordSafe.
 */
public final class GeminiProvider implements CommitMessageProvider {

    private static final String API_BASE =
        "https://generativelanguage.googleapis.com/v1beta/models/";

    @Override
    public @NotNull String generate(@NotNull AiRequest request) throws Exception {
        String systemPrompt = request.instructions();
        String userPrompt = request.user();
        CommitMessageSettings settings = CommitMessageSettings.getInstance();
        String apiKey = settings.loadApiKey(Id.GEMINI);
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException(
                "Gemini API key not configured. Go to " + CommitMessageSettings.SETTINGS_PATH + ".");
        }
        String model = request.modelOr(settings.settings().geminiModel);
        // Key goes in a header, not the query string, so it cannot leak through URLs in logs or exceptions.
        String url = API_BASE + java.net.URLEncoder.encode(model, StandardCharsets.UTF_8) + ":generateContent";

        // Gemini supports a systemInstruction field (v1beta)
        String body = "{"
            + "\"systemInstruction\":{"
            + "\"parts\":[{\"text\":" + JsonUtil.quoted(systemPrompt) + "}]},"
            + "\"contents\":[{"
            + "\"parts\":[{\"text\":" + JsonUtil.quoted(userPrompt) + "}]"
            + "}]"
            // Reviews must give the same findings on every run.
            + (request.kind() == AiRequest.Kind.REVIEW ? ",\"generationConfig\":{\"temperature\":0}" : "")
            + "}";

        HttpClient client = SharedHttp.client(Duration.ofSeconds(30));
        HttpRequest httpRequest = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .header("Content-Type", "application/json")
            .header("x-goog-api-key", apiKey)
            .timeout(request.timeout())
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
            .build();

        HttpResponse<String> response =
            client.send(httpRequest, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new RuntimeException(
                "Gemini API error " + response.statusCode() + ": " + AiOutputSanitizer.errorDetail(response.body()));
        }
        request.requireComplete("Gemini", "MAX_TOKENS".equals(
            JsonUtil.extractStringAtPath(response.body(), "candidates", 0, "finishReason")));
        String text = answerText(response.body());
        if (text == null) {
            throw new RuntimeException("Unexpected Gemini response: " + AiOutputSanitizer.errorDetail(response.body()));
        }
        return text.trim();
    }

    /** All text parts of the first candidate joined, thoughts left out; {@code null} when there are none. */
    static String answerText(String body) {
        if (!(JsonUtil.parse(body) instanceof Map<?, ?> root) || !(root.get("candidates") instanceof List<?> candidates)
            || candidates.isEmpty() || !(candidates.get(0) instanceof Map<?, ?> first)
            || !(first.get("content") instanceof Map<?, ?> content) || !(content.get("parts") instanceof List<?> parts)) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (Object part : parts) {
            if (part instanceof Map<?, ?> p && p.get("text") instanceof String text && !Boolean.TRUE.equals(p.get("thought"))) {
                out.append(text);
            }
        }
        return out.length() == 0 ? null : out.toString();
    }

    @Override
    public @NotNull Id id() { return Id.GEMINI; }
}
