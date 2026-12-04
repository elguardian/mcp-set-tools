package io.github.elguardian.mcpsettools.markdown.internal;

import org.commonmark.ext.task.list.items.TaskListItemMarker;
import org.commonmark.ext.task.list.items.TaskListItemsExtension;
import org.commonmark.node.*;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.NodeRenderer;
import org.commonmark.renderer.markdown.MarkdownNodeRendererContext;
import org.commonmark.renderer.markdown.MarkdownNodeRendererFactory;
import org.commonmark.renderer.markdown.MarkdownRenderer;

import java.util.List;
import java.util.Set;

/** Shared singletons and low-level AST node factories for the markdown library. */
public final class MdShared {

    private MdShared() {}

    public static final List<org.commonmark.Extension> EXTENSIONS =
            List.of(TaskListItemsExtension.create());

    public static final Parser PARSER = Parser.builder()
            .extensions(EXTENSIONS)
            .build();

    /** MarkdownRenderer with a custom handler for TaskListItemMarker. */
    public static final MarkdownRenderer RENDERER = MarkdownRenderer.builder()
            .extensions(EXTENSIONS)
            .nodeRendererFactory(new MarkdownNodeRendererFactory() {
                @Override
                public NodeRenderer create(MarkdownNodeRendererContext ctx) {
                    return new NodeRenderer() {
                        @Override
                        public Set<Class<? extends Node>> getNodeTypes() {
                            return Set.of(TaskListItemMarker.class);
                        }
                        @Override
                        public void render(Node node) {
                            TaskListItemMarker m = (TaskListItemMarker) node;
                            ctx.getWriter().raw(m.isChecked() ? "[x] " : "[ ] ");
                        }
                    };
                }
                @Override
                public Set<Character> getSpecialCharacters() { return Set.of(); }
            })
            .build();

    // ── node factories ────────────────────────────────────────────────────────

    public static Heading heading(int level, String text) {
        Heading h = new Heading();
        h.setLevel(level);
        h.appendChild(new Text(text != null ? text : ""));
        return h;
    }

    public static BulletList bulletList() {
        BulletList bl = new BulletList();
        bl.setBulletMarker('-');
        return bl;
    }

    public static ListItem taskItem(boolean checked) {
        ListItem li = new ListItem();
        li.appendChild(new TaskListItemMarker(checked));
        return li;
    }

    public static ListItem plainItem() {
        return new ListItem();
    }

    public static void appendLinkToPara(Paragraph p, String url, String label) {
        Link link = new Link();
        link.setDestination(url != null ? url : "");
        link.appendChild(new Text(label != null ? label : ""));
        p.appendChild(link);
    }

    /** Extracts all plain text from a node tree (strips markup). */
    public static String extractText(Node node) {
        StringBuilder sb = new StringBuilder();
        for (Node child = node.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof Text t) sb.append(t.getLiteral());
            else sb.append(extractText(child));
        }
        return sb.toString();
    }

    /** Whether a ListItem has a TaskListItemMarker. */
    public static boolean isTaskItem(ListItem li) {
        return li.getFirstChild() instanceof TaskListItemMarker;
    }

    /** Whether the TaskListItemMarker on a ListItem is checked. Returns false if not a task item. */
    public static boolean isChecked(ListItem li) {
        return li.getFirstChild() instanceof TaskListItemMarker m && m.isChecked();
    }

    /** Serializes a ListItem to a markdown string like "- [ ] title\n  > event". */
    public static String renderItem(ListItem item) {
        StringBuilder sb = new StringBuilder();
        for (Node child = item.getFirstChild(); child != null; child = child.getNext()) {
            if (child instanceof TaskListItemMarker m) {
                sb.append(m.isChecked() ? "- [x] " : "- [ ] ");
            } else if (child instanceof Paragraph p) {
                sb.append(renderInline(p)).append('\n');
            } else if (child instanceof BlockQuote bq) {
                for (Node bqChild = bq.getFirstChild(); bqChild != null; bqChild = bqChild.getNext()) {
                    if (bqChild instanceof Paragraph p) {
                        boolean lineStart = true;
                        for (Node n = p.getFirstChild(); n != null; n = n.getNext()) {
                            if (n instanceof SoftLineBreak) {
                                sb.append('\n');
                                lineStart = true;
                            } else {
                                if (lineStart) { sb.append("  > "); lineStart = false; }
                                sb.append(renderInlineNode(n));
                            }
                        }
                        sb.append('\n');
                    }
                }
            }
        }
        return sb.toString().stripTrailing();
    }

    public static String renderInline(Paragraph p) {
        StringBuilder sb = new StringBuilder();
        for (Node child = p.getFirstChild(); child != null; child = child.getNext()) {
            sb.append(renderInlineNode(child));
        }
        return sb.toString();
    }

    public static String renderInlineNode(Node node) {
        if (node instanceof Text t) return t.getLiteral();
        if (node instanceof Link l) return "[" + extractText(l) + "](" + l.getDestination() + ")";
        if (node instanceof StrongEmphasis se) return "**" + extractText(se) + "**";
        if (node instanceof Emphasis em) return "*" + extractText(em) + "*";
        if (node instanceof Code c) return "`" + c.getLiteral() + "`";
        if (node instanceof SoftLineBreak) return "\n";
        if (node instanceof HardLineBreak) return "  \n";
        return extractText(node);
    }

    /** Re-parses a serialized item markdown string into a fresh ListItem node. */
    public static ListItem reparsedItem(String line) {
        if (line == null || line.isBlank()) {
            ListItem li = taskItem(false);
            li.appendChild(new Paragraph());
            return li;
        }
        Document parsed = (Document) PARSER.parse(line);
        for (Node block = parsed.getFirstChild(); block != null; block = block.getNext()) {
            if (block instanceof BulletList bl) {
                for (Node child = bl.getFirstChild(); child != null; child = child.getNext()) {
                    if (child instanceof ListItem li) { child.unlink(); return li; }
                }
            }
        }
        ListItem li = taskItem(false);
        Paragraph p = new Paragraph();
        p.appendChild(new Text(line.replaceFirst("^- \\[.\\] ", "").trim()));
        li.appendChild(p);
        return li;
    }
}
