package com.github.prepushchecker.commitgen.providers;

import com.github.prepushchecker.commitgen.AiOutputSanitizer;
import com.github.prepushchecker.commitgen.AiRequest;
import com.github.prepushchecker.commitgen.CommitMessageProvider;
import com.github.prepushchecker.commitgen.CommitMessageSettings;
import org.jetbrains.annotations.NotNull;

import java.net.http.HttpResponse;
import java.util.Map;

/**
 * Sends requests to the OpenAI Chat Completions API.
 * Requires an OpenAI API key stored in PasswordSafe.
 */
public final class OpenAiProvider implements CommitMessageProvider {

    private static final String API_URL = "https://api.openai.com/v1/chat/completions";

    @Override
    public @NotNull String generate(@NotNull AiRequest request) throws Exception {
        CommitMessageSettings settings = CommitMessageSettings.getInstance();
        String apiKey = settings.loadApiKey(Id.OPENAI);
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalStateException(
                "OpenAI API key not configured. Go to " + CommitMessageSettings.SETTINGS_PATH + ".");
        }
        HttpResponse<String> response = ChatCompletions.send(API_URL, Map.of("Authorization", "Bearer " + apiKey), request,
            request.modelOr(settings.settings().openAiModel));
        if (response.statusCode() != 200) {
            throw new RuntimeException(
                "OpenAI API error " + response.statusCode() + ": " + AiOutputSanitizer.errorDetail(response.body()));
        }
        return ChatCompletions.content("OpenAI", request, response.body());
    }

    @Override
    public @NotNull Id id() { return Id.OPENAI; }
}
