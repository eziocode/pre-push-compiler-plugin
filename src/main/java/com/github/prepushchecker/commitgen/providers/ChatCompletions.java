package com.github.prepushchecker.commitgen.providers;

import com.github.prepushchecker.commitgen.AiOutputSanitizer;
import com.github.prepushchecker.commitgen.AiRequest;
import com.github.prepushchecker.commitgen.JsonUtil;
import org.jetbrains.annotations.NotNull;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/** The Chat Completions request and answer shared by OpenAI and GitHub Copilot. */
final class ChatCompletions {

    /** Room for reasoning tokens, which count toward {@code max_completion_tokens}. */
    private static final int REASONING_TOKENS = 8_192;
    /** Output limit every chat model accepts. */
    private static final int SMALL_OUTPUT_TOKENS = 4_096;

    /**
     * What to send beyond the prompt.
     *
     * @param temperature     send temperature 0 (reviews: the same findings on every run)
     * @param maxTokens       output limit
     * @param completionLimit name the limit {@code max_completion_tokens}, as reasoning models require
     */
    record Params(boolean temperature, int maxTokens, boolean completionLimit) {
        static @NotNull Params of(@NotNull AiRequest request) {
            return new Params(request.kind() == AiRequest.Kind.REVIEW, request.maxOutputTokens(), false);
        }

        /** The parameters without what a 400 answer complains about; {@code this} when it is about something else. */
        @NotNull Params without(@NotNull String error) {
            if (!completionLimit && error.contains("max_completion_tokens")) {
                return new Params(temperature, maxTokens + REASONING_TOKENS, true);
            }
            if (temperature && error.contains("temperature")) return new Params(false, maxTokens, completionLimit);
            if (maxTokens > SMALL_OUTPUT_TOKENS && !completionLimit && error.contains("max_tokens")) {
                return new Params(temperature, SMALL_OUTPUT_TOKENS, false);
            }
            return this;
        }
    }

    private ChatCompletions() {}

    static @NotNull String body(@NotNull AiRequest request, @NotNull String model, @NotNull Params p) {
        return "{"
            + "\"model\":" + JsonUtil.quoted(model) + ","
            + (p.completionLimit() ? "\"max_completion_tokens\":" : "\"max_tokens\":") + p.maxTokens() + ","
            + (p.temperature() ? "\"temperature\":0," : "")
            + "\"messages\":["
            + "{\"role\":\"system\",\"content\":" + JsonUtil.quoted(request.instructions()) + "},"
            + "{\"role\":\"user\",\"content\":" + JsonUtil.quoted(request.user()) + "}"
            + "]}";
    }

    /** Sends the request; a 400 about a parameter the model does not take is asked again without it. */
    static @NotNull HttpResponse<String> send(@NotNull String url, @NotNull Map<String, String> headers,
                                              @NotNull AiRequest request, @NotNull String model) throws Exception {
        Params params = Params.of(request);
        while (true) {
            HttpRequest.Builder http = HttpRequest.newBuilder()
                .uri(URI.create(url))
                .header("Content-Type", "application/json")
                .timeout(request.timeout())
                .POST(HttpRequest.BodyPublishers.ofString(body(request, model, params), StandardCharsets.UTF_8));
            headers.forEach(http::header);
            HttpResponse<String> response = SharedHttp.client(Duration.ofSeconds(30))
                .send(http.build(), HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 400 || response.body() == null) return response;
            Params next = params.without(response.body());
            if (next.equals(params)) return response;
            params = next;
        }
    }

    static @NotNull String content(@NotNull String label, @NotNull AiRequest request, @NotNull String body) {
        request.requireComplete(label, "length".equals(JsonUtil.extractStringAtPath(body, "choices", 0, "finish_reason")));
        String content = JsonUtil.extractStringAtPath(body, "choices", 0, "message", "content");
        if (content == null) {
            throw new RuntimeException("Unexpected " + label + " response: " + AiOutputSanitizer.errorDetail(body));
        }
        return content.trim();
    }
}
