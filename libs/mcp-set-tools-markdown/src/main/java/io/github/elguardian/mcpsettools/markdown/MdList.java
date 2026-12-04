package io.github.elguardian.mcpsettools.markdown;

import io.github.elguardian.mcpsettools.markdown.internal.MdShared;
import org.commonmark.node.BulletList;

import java.util.function.Consumer;

/** Builds a bullet list. Used inside {@link Doc#taskList} and {@link Doc#list} lambdas. */
public final class MdList implements List {

    final BulletList node;

    MdList() {
        this.node = MdShared.bulletList();
    }

    @Override
    public List unchecked(String text) {
        node.appendChild(((MdItem) MdItem.unchecked(text)).node);
        return this;
    }

    @Override
    public List unchecked(Consumer<Item> builder) {
        MdItem item = new MdItem(MdShared.taskItem(false));
        // ensure mainPara exists — constructor already handles this
        builder.accept(item);
        node.appendChild(item.node);
        return this;
    }

    @Override
    public List checked(String text) {
        node.appendChild(((MdItem) MdItem.checked(text)).node);
        return this;
    }

    @Override
    public List item(String text) {
        node.appendChild(((MdItem) MdItem.plain(text)).node);
        return this;
    }

    @Override
    public List item(Consumer<Item> builder) {
        MdItem item = new MdItem(MdShared.plainItem());
        builder.accept(item);
        node.appendChild(item.node);
        return this;
    }

    @Override
    public List item(Item prebuilt) {
        node.appendChild(((MdItem) prebuilt).node);
        return this;
    }
}
