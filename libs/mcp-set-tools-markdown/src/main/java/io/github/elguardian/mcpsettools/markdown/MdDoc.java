package io.github.elguardian.mcpsettools.markdown;

import io.github.elguardian.mcpsettools.markdown.internal.MdShared;
import org.commonmark.node.*;

import java.util.ArrayList;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** Entry point: build, parse, query and mutate CommonMark markdown documents. */
public final class MdDoc implements Doc {

    private final Document document;

    private MdDoc(Document document) {
        this.document = document;
    }

    // ── factories ─────────────────────────────────────────────────────────────

    public static Doc create() {
        return new MdDoc(new Document());
    }

    public static Doc parse(String markdown) {
        return new MdDoc((Document) MdShared.PARSER.parse(markdown != null ? markdown : ""));
    }

    // ── build ─────────────────────────────────────────────────────────────────

    @Override
    public Doc h(int level, String text) {
        document.appendChild(MdShared.heading(level, text));
        return this;
    }

    @Override public Doc h1(String text) { return h(1, text); }
    @Override public Doc h2(String text) { return h(2, text); }
    @Override public Doc h3(String text) { return h(3, text); }

    @Override
    public Doc para(Consumer<Inline> content) {
        Paragraph p = new Paragraph();
        content.accept(new MdInline(p));
        document.appendChild(p);
        return this;
    }

    @Override
    public Doc taskList(Consumer<List> content) {
        MdList list = new MdList();
        content.accept(list);
        document.appendChild(list.node);
        return this;
    }

    @Override
    public Doc list(Consumer<List> content) {
        MdList list = new MdList();
        content.accept(list);
        document.appendChild(list.node);
        return this;
    }

    @Override
    public Doc quote(Consumer<Block> content) {
        MdBlock block = new MdBlock();
        content.accept(block);
        BlockQuote bq = new BlockQuote();
        bq.appendChild(block.paragraph);
        document.appendChild(bq);
        return this;
    }

    @Override
    public Doc rule() {
        document.appendChild(new ThematicBreak());
        return this;
    }

    @Override
    public Doc raw(String verbatimMarkdown) {
        HtmlBlock block = new HtmlBlock();
        block.setLiteral(verbatimMarkdown != null ? verbatimMarkdown : "");
        document.appendChild(block);
        return this;
    }

    // ── query ─────────────────────────────────────────────────────────────────

    @Override
    public Stream<Section> sections() {
        java.util.List<Section> sections = new ArrayList<>();
        for (Node block = document.getFirstChild(); block != null; block = block.getNext()) {
            if (block instanceof Heading h) sections.add(new MdSection(h));
        }
        return sections.stream();
    }

    @Override
    public Optional<Section> section(String headingText) {
        return sections()
                .filter(s -> s.heading().equalsIgnoreCase(headingText.trim()))
                .findFirst();
    }

    @Override
    public Stream<Item> taskItems(Predicate<Section> sectionFilter) {
        return sections().filter(sectionFilter).flatMap(Section::taskItems);
    }

    // ── mutate ────────────────────────────────────────────────────────────────

    @Override
    public Section insertSectionBefore(int level, String newHeading, String... anchors) {
        Optional<Section> existing = section(newHeading);
        if (existing.isPresent()) return existing.get();

        Heading h = MdShared.heading(level, newHeading);
        BulletList list = MdShared.bulletList();

        Node anchor = null;
        outer:
        for (Node block = document.getFirstChild(); block != null; block = block.getNext()) {
            if (block instanceof Heading bh) {
                String text = MdShared.extractText(bh).toLowerCase();
                for (String a : anchors) {
                    if (text.startsWith(a.toLowerCase())) { anchor = block; break outer; }
                }
            }
        }

        if (anchor != null) {
            anchor.insertBefore(h);
            anchor.insertBefore(list);
        } else {
            document.appendChild(h);
            document.appendChild(list);
        }
        return new MdSection(h);
    }

    // ── output ────────────────────────────────────────────────────────────────

    @Override
    public String render() {
        return MdShared.RENDERER.render(document);
    }

    public Document node() {
        return document;
    }
}
