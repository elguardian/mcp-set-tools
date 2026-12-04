package io.github.elguardian.mcpsettools.markdown;

import io.github.elguardian.mcpsettools.markdown.internal.MdShared;
import org.commonmark.ext.task.list.items.TaskListItemMarker;
import org.commonmark.node.*;

import java.util.function.Consumer;

/** A list item — task (checked or unchecked) or plain. Factory + inline builder + query. */
public final class MdItem implements Item {

    final ListItem node;
    private final Paragraph mainPara;

    MdItem(ListItem node) {
        this.node = node;
        Paragraph found = null;
        for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof Paragraph p) { found = p; break; }
        }
        if (found == null) {
            found = new Paragraph();
            node.appendChild(found);
        }
        this.mainPara = found;
    }

    // ── factories ─────────────────────────────────────────────────────────────

    public static Item unchecked(String text) {
        ListItem li = MdShared.taskItem(false);
        Paragraph p = new Paragraph();
        if (text != null && !text.isEmpty()) p.appendChild(new Text(text));
        li.appendChild(p);
        return new MdItem(li);
    }

    public static Item checked(String text) {
        ListItem li = MdShared.taskItem(true);
        Paragraph p = new Paragraph();
        if (text != null && !text.isEmpty()) p.appendChild(new Text(text));
        li.appendChild(p);
        return new MdItem(li);
    }

    public static Item plain(String text) {
        ListItem li = MdShared.plainItem();
        Paragraph p = new Paragraph();
        if (text != null && !text.isEmpty()) p.appendChild(new Text(text));
        li.appendChild(p);
        return new MdItem(li);
    }

    /** Re-parses a serialized item string into a fresh MdItem. */
    public static Item parse(String markdownLine) {
        return new MdItem(MdShared.reparsedItem(markdownLine));
    }

    // ── inline builder ────────────────────────────────────────────────────────

    @Override
    public Item text(String text) {
        if (text != null && !text.isEmpty()) mainPara.appendChild(new Text(text));
        return this;
    }

    @Override
    public Item link(String url, String label) {
        MdShared.appendLinkToPara(mainPara, url, label);
        return this;
    }

    @Override
    public Item bold(String text) {
        StrongEmphasis se = new StrongEmphasis();
        se.appendChild(new Text(text != null ? text : ""));
        mainPara.appendChild(se);
        return this;
    }

    @Override
    public Item italic(String text) {
        Emphasis em = new Emphasis();
        em.appendChild(new Text(text != null ? text : ""));
        mainPara.appendChild(em);
        return this;
    }

    @Override
    public Item code(String text) {
        Code c = new Code();
        c.setLiteral(text != null ? text : "");
        mainPara.appendChild(c);
        return this;
    }

    @Override
    public Item quote(Consumer<Block> content) {
        MdBlock block = new MdBlock();
        content.accept(block);
        BlockQuote bq = new BlockQuote();
        bq.appendChild(block.paragraph);
        node.appendChild(bq);
        return this;
    }

    // ── query ─────────────────────────────────────────────────────────────────

    @Override
    public boolean isTask() {
        return MdShared.isTaskItem(node);
    }

    @Override
    public boolean checked() {
        return MdShared.isChecked(node);
    }

    @Override
    public String text() {
        return MdShared.extractText(mainPara);
    }

    @Override
    public String render() {
        return MdShared.renderItem(node);
    }
}
