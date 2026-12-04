package io.github.elguardian.mcpsettools.markdown;

import io.github.elguardian.mcpsettools.markdown.internal.MdShared;
import org.commonmark.node.*;

/** Builds inline content inside a paragraph. */
public final class MdInline implements Inline {

    final Paragraph paragraph;

    MdInline(Paragraph paragraph) {
        this.paragraph = paragraph;
    }

    @Override
    public Inline text(String text) {
        if (text != null && !text.isEmpty()) paragraph.appendChild(new Text(text));
        return this;
    }

    @Override
    public Inline link(String url, String displayText) {
        Link link = new Link();
        link.setDestination(url != null ? url : "");
        link.appendChild(new Text(displayText != null ? displayText : ""));
        paragraph.appendChild(link);
        return this;
    }

    @Override
    public Inline bold(String text) {
        StrongEmphasis se = new StrongEmphasis();
        se.appendChild(new Text(text != null ? text : ""));
        paragraph.appendChild(se);
        return this;
    }

    @Override
    public Inline italic(String text) {
        Emphasis em = new Emphasis();
        em.appendChild(new Text(text != null ? text : ""));
        paragraph.appendChild(em);
        return this;
    }

    @Override
    public Inline code(String text) {
        Code c = new Code();
        c.setLiteral(text != null ? text : "");
        paragraph.appendChild(c);
        return this;
    }

    /** Parses a markdown string and appends its inline nodes. */
    @Override
    public Inline raw(String markdown) {
        if (markdown == null || markdown.isEmpty()) return this;
        Document parsed = (Document) MdShared.PARSER.parse(markdown);
        Node first = parsed.getFirstChild();
        if (first instanceof Paragraph fp) {
            for (Node child = fp.getFirstChild(); child != null; ) {
                Node next = child.getNext();
                child.unlink();
                paragraph.appendChild(child);
                child = next;
            }
        } else {
            paragraph.appendChild(new Text(markdown));
        }
        return this;
    }
}
