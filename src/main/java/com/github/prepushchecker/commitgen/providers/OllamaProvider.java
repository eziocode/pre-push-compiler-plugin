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

/**
 * Sends requests to a locally running Ollama server.
 * No API key is required. The base URL defaults to {@code http://localhost:11434}
 * and is configurable via Settings.
 */
public final class OllamaProvider implements CommitMessageProvider {

    @Override
    public @NotNull String generate(@NotNull AiRequest request) throws Exception {
        String systemPrompt = request.instructions();
        String userPrompt = request.user();
        CommitMessageSettings.State s = CommitMessageSettings.getInstance().settings();
        String baseUrl = s.ollamaBaseUrl.replaceAll("/+$", "");
        String model   = request.modelOr(s.ollamaModel);
        String url = baseUrl + "/api/chat";

        String body = "{"
            + "\"model\":" + JsonUtil.quoted(model) + ","
            + "\"stream\":false,"
            // Reviews must give the same findings on every run: greedy sampling with a fixed seed.
            + options(request)
            + "\"messages\":["
            + "{\"role\":\"system\",\"content\":" + JsonUtil.quoted(systemPrompt) + "},"
            + "{\"role\":\"user\",\"content\":" + JsonUtil.quoted(userPrompt) + "}"
            + "]}";

        HttpClient client = SharedHttp.client(Duration.ofSeconds(15));
        HttpRequest httpRequest = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .header("Content-Type", "application/json")
            .timeout(request.kind() != AiRequest.Kind.COMPLETION
                && request.timeout().compareTo(Duration.ofSeconds(120)) < 0
                ? Duration.ofSeconds(120) : request.timeout())
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
            .build();

        HttpResponse<String> response;
        try {
            response = client.send(httpRequest, HttpResponse.BodyHandlers.ofString());
        } catch (java.net.ConnectException e) {
            throw new RuntimeException(
                "Cannot connect to Ollama at " + baseUrl
                    + ". Make sure Ollama is running (`ollama serve`).", e);
        }
        if (response.statusCode() != 200) {
            throw new RuntimeException(
                "Ollama error " + response.statusCode() + ": " + AiOutputSanitizer.errorDetail(response.body()));
        }
        request.requireComplete("Ollama", "length".equals(JsonUtil.extractStringAtPath(response.body(), "done_reason")));
        String content = JsonUtil.extractStringAtPath(response.body(), "message", "content");
        if (content == null) {
            throw new RuntimeException("Unexpected Ollama response: " + AiOutputSanitizer.errorDetail(response.body()));
        }
        return content.trim();
    }

    @Override
    public @NotNull Id id() { return Id.OLLAMA; }

    /**
     * Sampling options. Reviews: greedy with a fixed seed (same findings every run). Inline
     * completions: near-greedy and capped at the request's output budget, so a local model stops
     * instead of writing a whole file.
     */
    static String options(AiRequest request) {
        return switch (request.kind()) {
            case REVIEW -> "\"options\":{\"temperature\":0,\"seed\":0,\"num_ctx\":" + contextWindow(request) + "},";
            case COMPLETION -> "\"options\":{\"temperature\":0.1,\"num_predict\":" + request.maxOutputTokens() + "},";
            default -> "\"options\":{\"num_ctx\":" + contextWindow(request) + "},";
        };
    }

    /**
     * Context window for the whole prompt plus the answer. Without it Ollama uses its small default
     * (2-4k tokens) and silently drops the start of a longer prompt: the rules and the first files.
     * Three characters per token is on the safe side for code. Ollama lowers it to what the model has.
     */
    static int contextWindow(AiRequest request) {
        int tokens = (request.instructions().length() + request.user().length()) / 3 + request.maxOutputTokens();
        return Math.min(65_536, Math.max(4_096, (tokens / 1024 + 1) * 1024));
    }
}
