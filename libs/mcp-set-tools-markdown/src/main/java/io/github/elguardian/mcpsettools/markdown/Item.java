package io.github.elguardian.mcpsettools.markdown;

import java.util.function.Consumer;

/** A list item — task (checked or unchecked) or plain. */
public interface Item {

    // ── factories ─────────────────────────────────────────────────────────────

    static Item unchecked(String text)     { return MdItem.unchecked(text); }
    static Item checked(String text)       { return MdItem.checked(text); }
    static Item plain(String text)         { return MdItem.plain(text); }
    static Item parse(String markdownLine) { return MdItem.parse(markdownLine); }

    // ── inline builder ────────────────────────────────────────────────────────

    Item text(String text);
    Item link(String url, String label);
    Item bold(String text);
    Item italic(String text);
    Item code(String text);
    Item quote(Consumer<Block> content);

    // ── query ─────────────────────────────────────────────────────────────────

    boolean isTask();
    boolean checked();
    String text();
    String render();
}
