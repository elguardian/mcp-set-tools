package io.github.elguardian.mcpsettools.markdown;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MdDocTest {

    @Test
    void buildAndRender() {
        String md = Doc.create()
                .h1("TODO 2026-12-04")
                .h2("My tasks")
                .taskList(list -> list
                        .unchecked("Call Alice")
                        .checked("Write report"))
                .rule()
                .para(p -> p.italic("footer"))
                .render();

        assertTrue(md.contains("# TODO 2026-12-04"), "h1 missing");
        assertTrue(md.contains("- [ ] Call Alice"), "unchecked missing:\n" + md);
        assertTrue(md.contains("- [x] Write report"), "checked missing:\n" + md);
        assertTrue(md.contains("---") || md.contains("___"), "rule missing");
    }

    @Test
    void parseUncheckedItems() {
        String content = """
                ## Carry-forward
                - [ ] Fix bug
                  > comment by alice
                - [x] Done task

                ## FYI
                - [ ] Should be excluded
                """;

        java.util.List<Item> unchecked = Doc.parse(content)
                .taskItems(s -> !s.heading().toLowerCase().contains("fyi"))
                .filter(item -> !item.checked())
                .toList();

        assertEquals(1, unchecked.size(), "expected 1 unchecked item, got: " + unchecked.size());
        assertTrue(unchecked.get(0).text().contains("Fix bug"), "text: " + unchecked.get(0).text());
    }

    @Test
    void insertTask() {
        String content = Doc.create()
                .h1("TODO 2026-12-04")
                .h2("My tasks")
                .taskList(list -> list.unchecked("Existing task"))
                .h2("New · 09:00 → 10:00")
                .render();

        Doc doc = Doc.parse(content);
        doc.section("My tasks").orElseThrow().append(Item.unchecked("New task"));

        String updated = doc.render();
        assertTrue(updated.contains("Existing task"), "existing task missing");
        assertTrue(updated.contains("New task"), "new task missing");
    }

    @Test
    void insertSectionBefore() {
        String content = Doc.create()
                .h1("TODO 2026-12-04")
                .h2("New · 09:00 → 10:00")
                .taskList(list -> list.unchecked("item"))
                .render();

        Doc doc = Doc.parse(content);
        Section myTasks = doc.insertSectionBefore(2, "My tasks", "New", "FYI");
        myTasks.append(Item.unchecked("Added task"));

        String updated = doc.render();
        int myTasksPos = updated.indexOf("## My tasks");
        int newPos = updated.indexOf("## New");
        assertTrue(myTasksPos >= 0, "My tasks not found");
        assertTrue(newPos >= 0, "New section not found");
        assertTrue(myTasksPos < newPos, "My tasks should be before New; positions: " + myTasksPos + " vs " + newPos);
        assertTrue(updated.contains("Added task"), "Added task missing");
    }

    @Test
    void itemInlineBuilder() {
        Item item = Item.unchecked(null)
                .link("https://example.com", "JBEAP-1234")
                .text(" Fix memory leak — open")
                .quote(q -> q
                        .line("comment by bob · 1h ago — Reproduced")
                        .line("ci_update · 30m ago — CI: failure"));

        String rendered = item.render();
        assertTrue(rendered.startsWith("- [ ]"), "marker missing: " + rendered);
        assertTrue(rendered.contains("[JBEAP-1234](https://example.com)"), "link missing: " + rendered);
        assertTrue(rendered.contains("Reproduced"), "quote line 1 missing: " + rendered);
        assertTrue(rendered.contains("CI: failure"), "quote line 2 missing: " + rendered);
    }
}
