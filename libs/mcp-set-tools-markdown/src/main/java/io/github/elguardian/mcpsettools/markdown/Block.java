package io.github.elguardian.mcpsettools.markdown;

import java.util.function.Consumer;

/** Builds multi-line block content (used in blockquotes). */
public interface Block {
    Block line(String text);
    Block line(Consumer<Inline> content);
}
