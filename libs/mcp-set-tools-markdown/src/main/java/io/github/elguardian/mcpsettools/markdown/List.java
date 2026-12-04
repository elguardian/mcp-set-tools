package io.github.elguardian.mcpsettools.markdown;

import java.util.function.Consumer;

/**
 * Builds a bullet list.
 * Note: this type is named {@code List} and shadows {@code java.util.List} within this package —
 * use the fully-qualified name {@code java.util.List} in any source file that needs both.
 */
public interface List {
    List unchecked(String text);
    List unchecked(Consumer<Item> builder);
    List checked(String text);
    List item(String text);
    List item(Consumer<Item> builder);
    List item(Item prebuilt);
}
