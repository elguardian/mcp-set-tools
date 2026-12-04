package io.github.elguardian.mcpsettools.markdown;

/** Builds inline content inside a paragraph. */
public interface Inline {
    Inline text(String text);
    Inline link(String url, String displayText);
    Inline bold(String text);
    Inline italic(String text);
    Inline code(String text);
    Inline raw(String inlineMarkdown);
}
