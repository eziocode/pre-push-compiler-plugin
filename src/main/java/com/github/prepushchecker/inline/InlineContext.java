package com.github.prepushchecker.inline;

import java.util.List;

/**
 * What the model sees for one inline suggestion request.
 *
 * @param prefix  current file text right before the caret (line-aligned window)
 * @param suffix  current file text right after the caret (line-aligned window)
 * @param related outlines and snippets from elsewhere in the project, most useful first
 * @param header  the file's import header when the prefix window does not reach it, else ""
 * @param edits   regions the user edited recently (other places than the caret), newest first
 * @param indent  the file's indentation unit (a tab or N spaces)
 */
public record InlineContext(String filePath, String language, String prefix, String suffix, List<Snippet> related,
                            String header, List<Snippet> edits, String indent) {

    public InlineContext(String filePath, String language, String prefix, String suffix, List<Snippet> related) {
        this(filePath, language, prefix, suffix, related, "", List.of(), "    ");
    }

    /** A titled excerpt of a related file. */
    public record Snippet(String title, String text) {}
}
