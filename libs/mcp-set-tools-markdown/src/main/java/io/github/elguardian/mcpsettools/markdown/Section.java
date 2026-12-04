package io.github.elguardian.mcpsettools.markdown;

import java.util.function.Consumer;
import java.util.stream.Stream;

/** A logical view over a section: heading + all blocks until the next same-level heading. */
public interface Section {
    String heading();
    int level();
    Stream<Item> items();
    Stream<Item> taskItems();
    Section append(Item item);
    Section append(Consumer<List> content);
}
