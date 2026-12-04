package io.github.elguardian.mcpsettools.markdown;

import io.github.elguardian.mcpsettools.markdown.internal.MdShared;
import org.commonmark.node.*;

import java.util.ArrayList;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * A logical view over a section: the heading node plus all blocks that follow it
 * up to the next heading of equal or higher level. Mutations operate on the live AST.
 */
public final class MdSection implements Section {

    private final Heading headingNode;

    MdSection(Heading headingNode) {
        this.headingNode = headingNode;
    }

    @Override
    public String heading() {
        return MdShared.extractText(headingNode);
    }

    @Override
    public int level() {
        return headingNode.getLevel();
    }

    @Override
    public Stream<Item> items() {
        return contentBlocks().stream()
                .filter(n -> n instanceof BulletList)
                .flatMap(bl -> {
                    java.util.List<Item> result = new ArrayList<>();
                    for (Node child = bl.getFirstChild(); child != null; child = child.getNext()) {
                        if (child instanceof ListItem li) result.add(new MdItem(li));
                    }
                    return result.stream();
                });
    }

    @Override
    public Stream<Item> taskItems() {
        return items().filter(Item::isTask);
    }

    @Override
    public Section append(Item item) {
        findOrCreateList().appendChild(((MdItem) item).node);
        return this;
    }

    @Override
    public Section append(Consumer<List> builder) {
        MdList list = new MdList();
        builder.accept(list);
        Node anchor = nextHeadingOrEnd();
        if (anchor != null) anchor.insertBefore(list.node);
        else headingNode.getParent().appendChild(list.node);
        return this;
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private java.util.List<Node> contentBlocks() {
        java.util.List<Node> blocks = new ArrayList<>();
        Node next = headingNode.getNext();
        while (next != null && !(next instanceof Heading h && h.getLevel() <= headingNode.getLevel())) {
            blocks.add(next);
            next = next.getNext();
        }
        return blocks;
    }

    private Node nextHeadingOrEnd() {
        Node next = headingNode.getNext();
        while (next != null) {
            if (next instanceof Heading h && h.getLevel() <= headingNode.getLevel()) return next;
            next = next.getNext();
        }
        return null;
    }

    private BulletList findOrCreateList() {
        for (Node block : contentBlocks()) {
            if (block instanceof BulletList bl) return bl;
        }
        BulletList list = MdShared.bulletList();
        Node anchor = nextHeadingOrEnd();
        if (anchor != null) anchor.insertBefore(list);
        else headingNode.getParent().appendChild(list);
        return list;
    }
}
