package io.github.elguardian.mcpsettools.status.tool;

import io.github.elguardian.mcpsettools.markdown.Block;
import io.github.elguardian.mcpsettools.markdown.Doc;
import io.github.elguardian.mcpsettools.markdown.Item;

import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/** Builds markdown documents from status data using MdDoc. No file I/O, no HTTP calls. */
final class StatusDigest {

    enum Classification { ACTION, FYI }

    private StatusDigest() {}

    // ── classify ─────────────────────────────────────────────────────────────

    static Classification classifyItem(ItemEvents item) {
        for (Event e : item.events()) {
            if (Event.REVIEW_REQUEST.equals(e.kind()) && !e.byMe()) return Classification.ACTION;
            if ((Event.COMMENT.equals(e.kind()) || Event.INLINE_COMMENT.equals(e.kind())) && !e.byMe()) return Classification.ACTION;
            if (Event.CI_UPDATE.equals(e.kind()) && "failure".equals(e.extra().get("ci_state"))) return Classification.ACTION;
            if (Event.STATE_CHANGE.equals(e.kind()) && !e.byMe()) return Classification.ACTION;
            if (Event.REVIEW.equals(e.kind()) && "changes_requested".equals(e.extra().get("review_state"))) return Classification.ACTION;
        }
        return Classification.FYI;
    }

    // ── daily TODO ───────────────────────────────────────────────────────────

    static String todoMarkdown(List<ItemEvents> newItems, List<String> carryForward,
            List<String> myTasks, Map<String, String> sources, Instant from, Instant to) {
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        Doc doc = Doc.create().h1("TODO " + today);

        doc.h2("Carry-forward");
        if (carryForward.isEmpty()) {
            doc.para(p -> p.italic("Nothing carried forward."));
        } else {
            doc.taskList(list -> carryForward.forEach(line -> list.item(Item.parse(line))));
        }

        doc.h2("My tasks");
        if (myTasks.isEmpty()) {
            doc.para(p -> p.raw("*No manual tasks. Use `add_task` to add one.*"));
        } else {
            doc.taskList(list -> myTasks.forEach(line -> list.item(Item.parse(line))));
        }

        doc.h2("New · " + formatInstant(from) + " → " + formatInstant(to));
        Map<String, List<ItemEvents>> actionBySource = new LinkedHashMap<>();
        List<ItemEvents> fyi = new ArrayList<>();
        for (ItemEvents item : newItems) {
            if (item.closed()) {
                fyi.add(item);
            } else if (classifyItem(item) == Classification.ACTION) {
                actionBySource.computeIfAbsent(
                        capitalize(item.source()) + " — " + item.instance(),
                        k -> new ArrayList<>()).add(item);
            } else {
                fyi.add(item);
            }
        }
        if (actionBySource.isEmpty()) {
            doc.para(p -> p.italic("No new action items."));
        } else {
            actionBySource.forEach((header, items) -> {
                doc.h3(header);
                doc.taskList(list -> items.forEach(item -> list.item(eventItem(item, 5))));
            });
        }

        doc.h2("FYI (no action needed)");
        if (fyi.isEmpty()) {
            doc.para(p -> p.italic("Nothing."));
        } else {
            doc.list(list -> fyi.forEach(item -> list.item(eventItem(item, 3))));
        }

        doc.rule();
        doc.para(p -> p.raw("*Window: " + formatInstant(from) + " → " + formatInstant(to) + "*  \n"
                + "*Sources: " + formatSources(sources) + "*"));
        return doc.render();
    }

    // ── bootstrap ────────────────────────────────────────────────────────────

    static String bootstrapMarkdown(List<ItemEvents> items, Map<String, String> sources, Instant now) {
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        Doc doc = Doc.create().h1("TODO " + today + " (Bootstrap)");
        doc.quote(q -> q.line(b -> b
                .text("First run — all currently open items. Check off what is done, then run ")
                .code("create_todo").text(" daily.")));

        Map<String, List<ItemEvents>> bySource = new LinkedHashMap<>();
        for (ItemEvents item : items) {
            bySource.computeIfAbsent(capitalize(item.source()) + " — " + item.instance(),
                    k -> new ArrayList<>()).add(item);
        }

        doc.h2("Currently open (" + items.size() + ")");
        if (items.isEmpty()) {
            doc.para(p -> p.italic("Nothing open."));
        } else {
            bySource.forEach((header, sourceItems) -> {
                doc.h3(header);
                doc.taskList(list -> sourceItems.forEach(item -> list.item(eventItem(item, 3))));
            });
        }

        doc.rule();
        doc.para(p -> p.raw("*Bootstrap: " + today + "*  \n*Sources: " + formatSources(sources) + "*"));
        return doc.render();
    }

    // ── weekly journal ───────────────────────────────────────────────────────

    static String weekMarkdown(List<ItemEvents> items, Map<String, String> sources,
            Instant from, Instant to) {
        LocalDate fromDate = LocalDate.ofInstant(from, ZoneId.systemDefault());
        LocalDate toDate = LocalDate.ofInstant(to, ZoneId.systemDefault());
        Doc doc = Doc.create().h1("Weekly journal — " + fromDate + " to " + toDate);

        List<ItemEvents> done = items.stream().filter(ItemEvents::closed).toList();
        List<ItemEvents> open = items.stream().filter(w -> !w.closed()).toList();

        doc.h2("Done (" + done.size() + ")");
        if (done.isEmpty()) {
            doc.para(p -> p.italic("Nothing completed this week."));
        } else {
            doc.taskList(list -> done.forEach(item -> {
                Item mi = Item.checked(null)
                        .link(item.url(), item.id())
                        .text(" " + safe(item.title()) + " — " + safe(item.state()));
                List<Event> mine = item.events().stream().filter(Event::byMe).limit(3).toList();
                if (!mine.isEmpty()) mi.quote(q -> addEventLines(q, mine));
                list.item(mi);
            }));
        }

        doc.h2("In progress (" + open.size() + ")");
        if (open.isEmpty()) {
            doc.para(p -> p.italic("Nothing in progress."));
        } else {
            doc.taskList(list -> open.forEach(item ->
                    list.unchecked(ui -> ui.link(item.url(), item.id())
                            .text(" " + safe(item.title()) + " — " + safe(item.state())))));
        }

        doc.h2("Activity by day");
        Map<LocalDate, long[]> byDay = new LinkedHashMap<>();
        for (ItemEvents item : items) {
            for (Event e : item.events()) {
                if (e.at() == null) continue;
                LocalDate d = LocalDate.ofInstant(e.at(), ZoneId.systemDefault());
                byDay.computeIfAbsent(d, k -> new long[2])[e.byMe() ? 0 : 1]++;
            }
        }
        StringBuilder table = new StringBuilder("| Day | My events | Others' events |\n|-----|-----------|----------------|\n");
        byDay.entrySet().stream().sorted(Map.Entry.<LocalDate, long[]>comparingByKey().reversed())
                .forEach(e -> table.append("| ").append(e.getKey())
                        .append(" | ").append(e.getValue()[0])
                        .append(" | ").append(e.getValue()[1]).append(" |\n"));
        doc.raw(table.toString());

        doc.rule();
        doc.para(p -> p.raw("*Window: " + fromDate + " → " + toDate + "*  \n*Sources: " + formatSources(sources) + "*"));
        return doc.render();
    }

    // ── monthly log ──────────────────────────────────────────────────────────

    static String monthMarkdown(StatusSources.Contributions githubContribs,
            List<ItemEvents> jiraItems, List<ItemEvents> gitlabItems,
            Map<String, String> sources, YearMonth month) {
        String title = month.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH) + " " + month.getYear();
        Doc doc = Doc.create().h1("Monthly work log — " + title);

        int totalPrs = 0, totalReviews = 0, totalCommits = 0, totalJiraIssues = 0, totalJiraComments = 0;

        if (githubContribs != null) {
            List<?> prs = githubContribs.prs();
            doc.h2("Pull requests I opened (" + prs.size() + ")");
            if (!prs.isEmpty()) {
                doc.list(list -> prs.forEach(pr -> {
                    Object pullRequest = StatusJson.at(pr, "pullRequest");
                    String repo = StatusJson.str(pullRequest, "repository", "nameWithOwner");
                    String num = StatusJson.str(pullRequest, "number");
                    String prTitle = StatusJson.str(pullRequest, "title");
                    String url = StatusJson.str(pullRequest, "url");
                    String state = StatusJson.str(pullRequest, "state");
                    list.item(i -> i.link(url, repo + "#" + num)
                            .text(" " + safe(prTitle) + " — " + (state != null ? state.toLowerCase() : "?")));
                }));
            }
            totalPrs = prs.size();

            List<?> reviews = githubContribs.reviews();
            doc.h2("Code reviews I gave (" + reviews.size() + ")");
            if (!reviews.isEmpty()) {
                doc.list(list -> reviews.forEach(rv -> {
                    Object pullRequest = StatusJson.at(rv, "pullRequest");
                    Object review = StatusJson.at(rv, "pullRequestReview");
                    String repo = StatusJson.str(pullRequest, "repository", "nameWithOwner");
                    String num = StatusJson.str(pullRequest, "number");
                    String prTitle = StatusJson.str(pullRequest, "title");
                    String url = StatusJson.str(pullRequest, "url");
                    String reviewUrl = StatusJson.str(review, "url");
                    String state = StatusJson.str(review, "state");
                    String body = StatusJson.excerpt(StatusJson.str(review, "body"));
                    StringBuilder detail = new StringBuilder(state != null ? state.toLowerCase() : "reviewed");
                    if (body != null && !body.isBlank()) detail.append(" — ").append(body);
                    if (reviewUrl != null) detail.append(" → [link](").append(reviewUrl).append(")");
                    String detailStr = detail.toString();
                    list.item(i -> i.link(url, repo + "#" + num).text(" " + safe(prTitle))
                            .quote(q -> q.line(detailStr)));
                }));
            }
            totalReviews = reviews.size();

            List<StatusSources.RepoCommits> commits = githubContribs.commits();
            int total = commits.stream().mapToInt(StatusSources.RepoCommits::count).sum();
            doc.h2("Commits (" + total + " across " + commits.size() + " repositories)");
            if (!commits.isEmpty()) {
                String login = githubContribs.login();
                String since = month.atDay(1).toString();
                String until = month.atEndOfMonth().toString();
                doc.list(list -> commits.forEach(rc -> {
                    String commitsUrl = "https://github.com/" + rc.repo()
                            + "/commits?author=" + login + "&since=" + since + "&until=" + until;
                    list.item(i -> i.bold(rc.repo()).text(" — " + rc.count() + " commits → ")
                            .link(commitsUrl, "view on GitHub"));
                }));
            }
            totalCommits = total;
        }

        if (!jiraItems.isEmpty()) {
            doc.h2("Jira issues I worked on (" + jiraItems.size() + ")");
            doc.list(list -> jiraItems.forEach(item -> {
                List<Event> myComments = item.events().stream()
                        .filter(e -> e.byMe() && Event.COMMENT.equals(e.kind())).toList();
                List<Event> stateChanges = item.events().stream()
                        .filter(e -> Event.STATE_CHANGE.equals(e.kind())).toList();
                List<Event> all = new ArrayList<>(myComments);
                all.addAll(stateChanges);
                Item mi = Item.plain(null)
                        .link(item.url(), item.id())
                        .text(" " + safe(item.title()) + " — " + safe(item.state()));
                if (!all.isEmpty()) mi.quote(q -> addEventLines(q, all));
                list.item(mi);
            }));
            totalJiraIssues = jiraItems.size();
            totalJiraComments += jiraItems.stream()
                    .mapToInt(i -> (int) i.events().stream()
                            .filter(e -> e.byMe() && Event.COMMENT.equals(e.kind())).count())
                    .sum();
        }

        if (!gitlabItems.isEmpty()) {
            doc.h2("GitLab merge requests I worked on (" + gitlabItems.size() + ")");
            doc.list(list -> gitlabItems.forEach(item ->
                    list.item(i -> i.link(item.url(), item.id())
                            .text(" " + safe(item.title()) + " — " + safe(item.state())))));
        }

        final int fPrs = totalPrs, fReviews = totalReviews, fCommits = totalCommits,
                fJiraIssues = totalJiraIssues, fJiraComments = totalJiraComments;
        doc.rule();
        doc.para(p -> p.raw("*Period: " + month.atDay(1) + " → " + month.atEndOfMonth() + "*  \n"
                + "*Total: " + fPrs + " PRs opened · " + fReviews + " reviews given · "
                + fCommits + " commits · " + fJiraIssues + " Jira issues · "
                + fJiraComments + " Jira comments*  \n"
                + "*Sources: " + formatSources(sources) + "*"));
        return doc.render();
    }

    // ── add_task helpers ──────────────────────────────────────────────────────

    static String minimalTodoFile(LocalDate today, String task) {
        return Doc.create()
                .h1("TODO " + today)
                .h2("My tasks")
                .taskList(list -> list.unchecked(task))
                .render();
    }

    static String insertTask(String content, String task) {
        Doc doc = Doc.parse(content);
        doc.section("My tasks")
                .orElseGet(() -> doc.insertSectionBefore(2, "My tasks", "New", "FYI"))
                .append(Item.unchecked(task));
        return doc.render();
    }

    // ── item helpers ──────────────────────────────────────────────────────────

    private static Item eventItem(ItemEvents item, int maxEvents) {
        Item mi = Item.unchecked(null)
                .link(item.url(), item.id())
                .text(" " + safe(item.title()) + " — " + safe(item.state()));
        List<Event> events = item.events().stream().limit(maxEvents).toList();
        if (!events.isEmpty()) mi.quote(q -> addEventLines(q, events));
        return mi;
    }

    private static void addEventLines(Block q, List<Event> events) {
        for (Event e : events) {
            StringBuilder sb = new StringBuilder();
            if (e.byMe()) sb.append("*(me)* ");
            sb.append(e.kind()).append(" by ").append(e.actor() != null ? e.actor() : "?");
            if (e.at() != null) sb.append(" · ").append(age(e.at())).append(" ago");
            if (e.summary() != null && !e.summary().isBlank()) sb.append(" — ").append(e.summary());
            final String suffix = e.url() != null ? " → [link](" + e.url() + ")" : "";
            final String line = sb.toString();
            q.line(b -> b.raw(line + suffix));
        }
    }

    // ── utilities ─────────────────────────────────────────────────────────────

    static String age(Instant t) {
        if (t == null) return "?";
        long minutes = Math.max(0, ChronoUnit.MINUTES.between(t, Instant.now()));
        if (minutes < 60) return minutes + "m";
        if (minutes < 48 * 60) return minutes / 60 + "h";
        return minutes / (24 * 60) + "d";
    }

    static String capitalize(String s) {
        if (s == null || s.isEmpty()) return s;
        return s.substring(0, 1).toUpperCase() + s.substring(1);
    }

    private static String safe(String s) {
        return s != null ? s.replace("\n", " ") : "";
    }

    private static String formatInstant(Instant t) {
        return t.toString().replace("T", " ").substring(0, 16) + "Z";
    }

    private static String formatSources(Map<String, String> sources) {
        return sources.entrySet().stream()
                .map(e -> e.getKey() + " (" + e.getValue() + ")")
                .collect(Collectors.joining(" · "));
    }
}
