package io.github.elguardian.mcpsettools.markdown;

import org.commonmark.node.*;

import java.util.function.Consumer;

/** Builds multi-line block content (used in blockquotes). Lines separated by SoftLineBreak. */
public final class MdBlock implements Block {

    final Paragraph paragraph = new Paragraph();

    @Override
    public Block line(String text) {
        if (paragraph.getFirstChild() != null) paragraph.appendChild(new SoftLineBreak());
        paragraph.appendChild(new Text(text != null ? text : ""));
        return this;
    }

    @Override
    public Block line(Consumer<Inline> content) {
        if (paragraph.getFirstChild() != null) paragraph.appendChild(new SoftLineBreak());
        Paragraph tmp = new Paragraph();
        content.accept(new MdInline(tmp));
        for (Node child = tmp.getFirstChild(); child != null; ) {
            Node next = child.getNext();
            child.unlink();
            paragraph.appendChild(child);
            child = next;
        }
        return this;
    }
}
