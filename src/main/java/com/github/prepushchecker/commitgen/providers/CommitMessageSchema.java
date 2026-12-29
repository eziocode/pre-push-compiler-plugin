package com.github.prepushchecker.commitgen.providers;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNull;

/**
 * Structured commit-message output for providers that can constrain the final answer to a JSON
 * Schema (codex app-server {@code outputSchema}). A schema leaves the model no room for a preamble,
 * a code fence or a trailing explanation, which the text sanitizer otherwise has to guess at.
 */
final class CommitMessageSchema {

    /**
     * Strict-mode compatible: every property required, no extra ones. What goes into the body is the
     * prompt's business ({@code CommitMessagePromptBuilder.MESSAGE_FORMAT}); a second rule here would
     * override it for this one provider.
     */
    static final String JSON_SCHEMA = "{\"type\":\"object\",\"properties\":{"
        + "\"subject\":{\"type\":\"string\",\"description\":\"The summary line\"},"
        + "\"body\":{\"type\":\"string\",\"description\":\"The body the instructions ask for, without the summary "
        + "line. Empty only when the project's own rules ask for a message without a body.\"}},"
        + "\"required\":[\"subject\",\"body\"],\"additionalProperties\":false}";

    /** The findings list of a review, as {@code ReviewPrompt.reviewSystemPrompt} describes it. */
    static final String REVIEW_SCHEMA = "{\"type\":\"object\",\"properties\":{\"findings\":{\"type\":\"array\",\"items\":{"
        + "\"type\":\"object\",\"properties\":{\"file\":{\"type\":\"string\"},\"line\":{\"type\":\"integer\"},"
        + "\"rule\":{\"type\":\"string\"},\"message\":{\"type\":\"string\"},\"suggestion\":{\"type\":\"string\"}},"
        + "\"required\":[\"file\",\"line\",\"rule\",\"message\",\"suggestion\"],\"additionalProperties\":false}}},"
        + "\"required\":[\"findings\"],\"additionalProperties\":false}";

    private CommitMessageSchema() {}

    /**
     * The commit message text of a {@code {"subject","body"}} answer; any other answer (a server that
     * ignored the schema, plain text) is returned unchanged for the usual cleanup.
     */
    static @NotNull String toText(@NotNull String answer) {
        String t = answer.strip();
        if (!t.startsWith("{")) return answer;
        try {
            JsonElement e = JsonParser.parseString(t);
            if (!e.isJsonObject()) return answer;
            JsonObject o = e.getAsJsonObject();
            JsonElement subject = o.get("subject");
            if (subject == null || !subject.isJsonPrimitive() || subject.getAsString().isBlank()) return answer;
            JsonElement body = o.get("body");
            String b = body != null && body.isJsonPrimitive() ? body.getAsString().strip() : "";
            return subject.getAsString().strip() + (b.isEmpty() ? "" : "\n\n" + b);
        } catch (RuntimeException ex) {
            return answer;
        }
    }

    /**
     * The readable text of a partial (still streaming) schema answer, so the commit field shows the
     * message forming rather than JSON. Text that is not a schema object yet comes back unchanged.
     */
    static @NotNull String partialText(@NotNull String partial) {
        String t = partial.stripLeading();
        if (!t.startsWith("{")) return partial;
        String subject = field(t, "subject");
        if (subject == null) return "";
        String body = field(t, "body");
        return body == null || body.isBlank() ? subject : subject + "\n\n" + body;
    }

    /** The (possibly unfinished) string value of {@code "name"} in {@code json}, unescaped; {@code null} if absent. */
    private static String field(@NotNull String json, @NotNull String name) {
        int key = json.indexOf("\"" + name + "\"");
        if (key < 0) return null;
        int colon = json.indexOf(':', key + name.length() + 2);
        if (colon < 0) return null;
        int q = colon + 1;
        while (q < json.length() && Character.isWhitespace(json.charAt(q))) q++;
        if (q >= json.length() || json.charAt(q) != '"') return null;
        StringBuilder out = new StringBuilder();
        for (int i = q + 1; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '"') break;
            if (c != '\\') {
                out.append(c);
                continue;
            }
            if (i + 1 >= json.length()) break; // escape cut off mid-stream
            char n = json.charAt(++i);
            switch (n) {
                case 'n' -> out.append('\n');
                case 't' -> out.append('\t');
                case 'r' -> { }
                case 'u' -> {
                    if (i + 4 >= json.length()) return out.toString();
                    try {
                        out.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16));
                    } catch (NumberFormatException e) {
                        return out.toString();
                    }
                    i += 4;
                }
                default -> out.append(n);
            }
        }
        return out.toString();
    }
}
