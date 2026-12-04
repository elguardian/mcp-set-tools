package io.github.elguardian.mcpsettools.status.tool;

import io.github.elguardian.mcpsettools.connectors.JiraApi;
import io.github.elguardian.mcpsettools.tool.Tool;
import io.github.elguardian.mcpsettools.tool.Schema;
import io.github.elguardian.mcpsettools.tool.Secrets;
import io.github.elguardian.mcpsettools.tool.ToolArgs;
import io.github.elguardian.mcpsettools.tool.ToolException;
import io.github.elguardian.mcpsettools.tool.Results;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

final class StatusTools {

    List<Tool> tools() {
        return List.of(dailyStatus(), createTodo(), addTask(), weekView(), monthLog(), setSecret(), gatherIssue());
    }

    // ── daily_status ─────────────────────────────────────────────────────────

    private Tool dailyStatus() {
        return new Tool("daily_status", "Live event fetch across Jira, GitHub and GitLab", """
                Fetches events that occurred in the window [mark, now] from all configured \
                sources (Jira issues, GitHub pull requests, GitLab merge requests). \
                Returns structured data including events by me and by others. \
                Does NOT write any files. Use create_todo to generate the daily TODO \
                file and advance the mark. Read only.""", true,
                Schema.object()
                        .strings("sources", "Restrict to these kinds: jira, github, gitlab", false)
                        .string("config", "Config file (default ~/.mcp-set-tools/status.json)", false)
                        .integer("since_hours", "Fallback window when no mark is saved", 24)
                        .bool("update_mark", "Save the current time as the new mark", false)
                        .integer("max_items", "Max items per source", 50)
                        .tableFormat().build(),
                args -> {
                    StatusConfig config = loadConfig(args);
                    StatusState state = StatusState.load(StatusState.defaultFile(config));
                    Instant now = Instant.now();
                    Instant from = state.mark != null ? state.mark
                            : now.minus(Duration.ofHours(Math.max(1, args.integer("since_hours", 24))));
                    Set<String> kinds = filterKinds(args);
                    List<StatusConfig.Instance> instances = config.instances.stream()
                            .filter(i -> kinds.contains(i.kind())).toList();
                    if (instances.isEmpty()) throw noInstances(config);
                    Map<String, String> sources = new LinkedHashMap<>();
                    List<ItemEvents> items = fetchAll(instances, from, now,
                            args.integer("max_items", 50), sources, args);
                    if (args.bool("update_mark", false)) {
                        try { state.save(now); } catch (IOException e) { /* non-fatal */ }
                    }
                    String digest = buildBriefDigest(items, sources, from, now);
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("since", from.toString());
                    m.put("until", now.toString());
                    m.put("sources", sources);
                    m.put("items", items.stream().map(StatusTools::itemView).toList());
                    m.put("digest", digest);
                    Results.table(m, items.stream().map(StatusTools::itemRow).toList(), null, args);
                    return m;
                });
    }

    // ── create_todo ───────────────────────────────────────────────────────────

    private Tool createTodo() {
        return new Tool("create_todo", "Create today's TODO file and advance the mark", """
                Fetches events since the last mark, merges with carry-forward unchecked items \
                from the previous TODO file and any manually added tasks, writes \
                TODO_YYYY-MM-DD.md under {todo_dir}/{year}/{month}/, and advances the mark. \
                When no mark exists (first run), bootstrap=true is assumed automatically: \
                fetches ALL currently open items (no date filter) to build the first TODO \
                from the full current state. \
                Use dry_run=true to preview without writing or advancing the mark.""", false,
                Schema.object()
                        .strings("sources", "Restrict to: jira, github, gitlab", false)
                        .string("config", "Config file", false)
                        .string("todo_dir", "Override base directory for TODO files", false)
                        .bool("bootstrap", "Force full current-state fetch regardless of mark (re-bootstrap)", false)
                        .bool("dry_run", "Preview without writing or advancing mark", false)
                        .build(),
                args -> {
                    StatusConfig config = loadConfig(args);
                    Path base = todoBase(args, config);
                    StatusState state = StatusState.load(StatusState.defaultFile(config));
                    Instant now = Instant.now();
                    boolean bootstrap = args.bool("bootstrap", false) || state.mark == null;
                    Set<String> kinds = filterKinds(args);
                    List<StatusConfig.Instance> instances = config.instances.stream()
                            .filter(i -> kinds.contains(i.kind())).toList();
                    if (instances.isEmpty()) throw noInstances(config);
                    Map<String, String> sources = new LinkedHashMap<>();
                    String content;
                    List<ItemEvents> items;
                    if (bootstrap) {
                        args.progress(0, 2, "fetching current state (bootstrap)");
                        items = fetchAllCurrentState(instances, now, 100, sources, args);
                        args.progress(1, 2, "building bootstrap TODO");
                        content = StatusDigest.bootstrapMarkdown(items, sources, now);
                    } else {
                        Instant from = state.mark;
                        args.progress(0, 4, "fetching events since " + StatusDigest.age(from));
                        items = fetchAll(instances, from, now, 100, sources, args);
                        args.progress(1, 4, "reading carry-forward");
                        LocalDate today = LocalDate.now(ZoneId.systemDefault());
                        List<String> carryForward = new ArrayList<>();
                        try {
                            Optional<Path> prev = TodoFiles.previousTodo(base, today);
                            if (prev.isPresent()) {
                                carryForward = TodoParser.uncheckedItems(Files.readString(prev.get()));
                            }
                        } catch (IOException e) { /* non-critical */ }
                        args.progress(2, 4, "reading existing tasks");
                        List<String> myTasks = new ArrayList<>();
                        Path todayFile = TodoFiles.todoFile(base, today);
                        if (Files.isRegularFile(todayFile)) {
                            try {
                                myTasks = TodoParser.myTasksSection(Files.readString(todayFile));
                            } catch (IOException e) { /* non-fatal */ }
                        }
                        args.progress(3, 4, "building TODO");
                        content = StatusDigest.todoMarkdown(items, carryForward, myTasks, sources, from, now);
                    }
                    LocalDate today = LocalDate.now(ZoneId.systemDefault());
                    Path todayFile = TodoFiles.todoFile(base, today);
                    if (!args.bool("dry_run", false)) {
                        Files.createDirectories(todayFile.getParent());
                        Files.writeString(todayFile, content);
                        state.save(now);
                    }
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("file", args.bool("dry_run", false) ? "(dry run)" : todayFile.toString());
                    m.put("bootstrap", bootstrap);
                    m.put("new_items", items.size());
                    m.put("sources", sources);
                    if (args.bool("dry_run", false)) m.put("content", content);
                    return m;
                });
    }

    // ── add_task ──────────────────────────────────────────────────────────────

    private Tool addTask() {
        return new Tool("add_task", "Add a manual task to today's TODO file", """
                Appends a task as `- [ ] {task}` under the ## My tasks section of today's \
                TODO_YYYY-MM-DD.md. Creates the file with a minimal header if it does not \
                exist yet. The task carries forward automatically to the next day until \
                explicitly checked off in the file.""", false,
                Schema.object()
                        .string("task", "Task description", true)
                        .string("config", "Config file", false)
                        .string("todo_dir", "Override base directory", false)
                        .build(),
                args -> {
                    StatusConfig config = loadConfig(args);
                    Path base = todoBase(args, config);
                    LocalDate today = LocalDate.now(ZoneId.systemDefault());
                    Path file = TodoFiles.todoFile(base, today);
                    String task = args.require("task");
                    if (!Files.isRegularFile(file)) {
                        Files.createDirectories(file.getParent());
                        Files.writeString(file, StatusDigest.minimalTodoFile(today, task));
                        return Map.of("file", file.toString(), "task", task, "action", "created");
                    }
                    Files.writeString(file, StatusDigest.insertTask(Files.readString(file), task));
                    return Map.of("file", file.toString(), "task", task, "action", "appended");
                });
    }

    // ── week_view ─────────────────────────────────────────────────────────────

    private Tool weekView() {
        return new Tool("week_view", "Weekly retrospective: what I did and what is pending", """
                Fetches events from the last N days (default 7) across all configured sources. \
                Shows closed/merged items (done) and open items (in progress), with an activity \
                table by day. Use save=true to write WEEK_YYYY-WNN.md to {todo_dir}/{year}/{month}/. \
                Read only unless save=true.""", true,
                Schema.object()
                        .integer("since_days", "Look-back window in days", 7)
                        .strings("sources", "Restrict to: jira, github, gitlab", false)
                        .string("config", "Config file", false)
                        .string("todo_dir", "Override base directory for output files", false)
                        .bool("save", "Write WEEK_YYYY-WNN.md", false)
                        .bool("digest_only", "Return only the markdown digest", false)
                        .tableFormat().build(),
                args -> {
                    StatusConfig config = loadConfig(args);
                    Instant now = Instant.now();
                    Instant from = now.minus(Duration.ofDays(Math.max(1, args.integer("since_days", 7))));
                    Set<String> kinds = filterKinds(args);
                    List<StatusConfig.Instance> instances = config.instances.stream()
                            .filter(i -> kinds.contains(i.kind())).toList();
                    if (instances.isEmpty()) throw noInstances(config);
                    Map<String, String> sources = new LinkedHashMap<>();
                    List<ItemEvents> items = fetchAll(instances, from, now, 100, sources, args);
                    String digest = StatusDigest.weekMarkdown(items, sources, from, now);
                    Path savedFile = null;
                    if (args.bool("save", false)) {
                        Path base = todoBase(args, config);
                        savedFile = TodoFiles.weekFile(base, LocalDate.now(ZoneId.systemDefault()));
                        Files.createDirectories(savedFile.getParent());
                        Files.writeString(savedFile, digest);
                    }
                    if (args.bool("digest_only", false)) return digest;
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("digest", digest);
                    m.put("done", items.stream().filter(ItemEvents::closed).count());
                    m.put("in_progress", items.stream().filter(w -> !w.closed()).count());
                    m.put("sources", sources);
                    if (savedFile != null) m.put("file", savedFile.toString());
                    return m;
                });
    }

    // ── month_log ─────────────────────────────────────────────────────────────

    private Tool monthLog() {
        return new Tool("month_log", "Monthly evidence log for performance review", """
                Collects all verifiable work done in a calendar month: pull requests opened, \
                code reviews given, commits by repository (via GitHub contributionsCollection), \
                Jira issues worked on with my comments, and GitLab merge requests. \
                Not distilled — every item with a link. \
                Use save=true to write MONTH_YYYY-MM.md to {todo_dir}/{year}/{month}/.""", true,
                Schema.object()
                        .string("month", "Month to report (YYYY-MM, default current month)", false)
                        .strings("sources", "Restrict to: jira, github, gitlab", false)
                        .string("config", "Config file", false)
                        .string("todo_dir", "Override base directory for output files", false)
                        .bool("save", "Write MONTH_YYYY-MM.md", false)
                        .bool("digest_only", "Return only the markdown", false)
                        .build(),
                args -> {
                    StatusConfig config = loadConfig(args);
                    YearMonth month = args.has("month") ? YearMonth.parse(args.require("month"))
                            : YearMonth.now(ZoneId.systemDefault());
                    Instant from = month.atDay(1).atStartOfDay(ZoneId.of("UTC")).toInstant();
                    Instant to = month.atEndOfMonth().atTime(23, 59, 59).atZone(ZoneId.of("UTC")).toInstant();
                    Set<String> kinds = filterKinds(args);
                    List<StatusConfig.Instance> instances = config.instances.stream()
                            .filter(i -> kinds.contains(i.kind())).toList();
                    if (instances.isEmpty()) throw noInstances(config);
                    Map<String, String> sources = new LinkedHashMap<>();
                    StatusSources.Contributions githubContribs = null;
                    List<ItemEvents> jiraItems = new ArrayList<>();
                    List<ItemEvents> gitlabItems = new ArrayList<>();
                    int idx = 0;
                    for (StatusConfig.Instance i : instances) {
                        args.progress(idx++, instances.size(), "fetching " + i.kind() + " " + i.name());
                        try {
                            if ("github".equals(i.kind())) {
                                githubContribs = StatusSources.fetchContributions(i, from, to);
                                sources.put("github " + i.name(), "ok");
                            } else {
                                List<ItemEvents> got = StatusSources.fetch(i, from, to, 200);
                                // For monthly: keep only my own events
                                List<ItemEvents> mine = got.stream()
                                        .map(item -> new ItemEvents(item.source(), item.instance(),
                                                item.id(), item.title(), item.url(), item.state(),
                                                item.events().stream().filter(Event::byMe).toList()))
                                        .filter(item -> !item.events().isEmpty())
                                        .toList();
                                if ("jira".equals(i.kind())) jiraItems.addAll(mine);
                                else gitlabItems.addAll(mine);
                                sources.put(i.kind() + " " + i.name(), "ok, " + got.size() + " item(s)");
                            }
                        } catch (Exception e) {
                            sources.put(i.kind() + " " + i.name(), "error: " + e.getMessage());
                        }
                    }
                    String digest = StatusDigest.monthMarkdown(githubContribs, jiraItems, gitlabItems, sources, month);
                    Path savedFile = null;
                    if (args.bool("save", false)) {
                        Path base = todoBase(args, config);
                        savedFile = TodoFiles.monthFile(base, month);
                        Files.createDirectories(savedFile.getParent());
                        Files.writeString(savedFile, digest);
                    }
                    if (args.bool("digest_only", false)) return digest;
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("digest", digest);
                    m.put("sources", sources);
                    int prs = githubContribs != null ? githubContribs.prs().size() : 0;
                    int reviews = githubContribs != null ? githubContribs.reviews().size() : 0;
                    int commits = githubContribs != null
                            ? githubContribs.commits().stream().mapToInt(StatusSources.RepoCommits::count).sum() : 0;
                    m.put("prs", prs);
                    m.put("reviews", reviews);
                    m.put("commits", commits);
                    m.put("jira_issues", jiraItems.size());
                    if (savedFile != null) m.put("file", savedFile.toString());
                    return m;
                });
    }

    // ── set_secret ────────────────────────────────────────────────────────────

    private Tool setSecret() {
        return new Tool("set_secret", "Set or clear a runtime token override", """
                Sets or clears a runtime override for JIRA_TOKEN, GITHUB_TOKEN, GITLAB_TOKEN, \
                JIRA_URL, JIRA_USER, etc. without restarting the MCP server. \
                Preferred alternative: write KEY=VALUE lines to ~/.mcp-set-tools/secrets.env.""", false,
                Schema.object()
                        .string("name", "Environment variable name to override", true)
                        .string("value", "New value; absent or empty clears the override", false)
                        .build(),
                args -> {
                    String name = args.require("name");
                    if (!args.has("value") || args.string("value", "").isBlank()) {
                        boolean wasSet = Secrets.overriddenNames().contains(name);
                        Secrets.clear(name);
                        return wasSet ? "Override for " + name + " cleared." : name + " had no override.";
                    }
                    Secrets.set(name, args.require("value"));
                    return "Override set for " + name + ". Active: " + Secrets.overriddenNames() + ".";
                });
    }

    // ── gather_issue ──────────────────────────────────────────────────────────

    private Tool gatherIssue() {
        return new Tool("gather_issue", "Gather all data for a Jira issue into a markdown file for AI analysis", """
                Fetches the full content of a Jira issue: description, all comments (full text), \
                attachments, issue links, subtasks, and the complete changelog. \
                Extracts GitHub and GitLab pull request / merge request URLs from text. \
                Writes SESSION.md under {output_dir}/{key}/ ready to load as AI context.""", false,
                Schema.object()
                        .string("key", "Jira issue key (e.g. JBEAP-30388)", true)
                        .string("config", "Config file", false)
                        .string("output_dir", "Base directory; file written to {output_dir}/{key}/SESSION.md (default: current working directory)", false)
                        .build(),
                args -> {
                    String key = args.require("key").toUpperCase().strip();
                    StatusConfig config = loadConfig(args);
                    StatusConfig.Instance jiraInst = config.instances.stream()
                            .filter(i -> "jira".equals(i.kind())).findFirst().orElse(null);
                    if (jiraInst == null) throw new ToolException("No Jira instance configured");
                    if (jiraInst.token() == null)
                        throw new ToolException("No token: set " + jiraInst.tokenEnv() + " in the environment");

                    JiraApi api = new JiraApi(jiraInst.url(), jiraInst.token(), jiraInst.user(), jiraInst.name());
                    args.progress(0, 3, "fetching " + key + " from Jira");

                    String fields = "summary,description,status,priority,issuetype,assignee,reporter,"
                            + "created,updated,duedate,fixVersions,labels,comment,attachment,"
                            + "issuelinks,subtasks,customfield_10886";
                    Object issue = api.issue(key, fields, "changelog,renderedFields");
                    Object f = StatusJson.at(issue, "fields");
                    Object rendered = StatusJson.at(issue, "renderedFields");
                    if (f == null) throw new ToolException("Issue not found: " + key);

                    args.progress(1, 3, "building markdown");
                    String md = buildIssueMarkdown(key, issue, f, rendered, jiraInst.url());

                    args.progress(2, 3, "writing SESSION.md");
                    Path base = args.has("output_dir") ? ToolArgs.path(args.require("output_dir"))
                            : Path.of(System.getProperty("user.dir"));
                    Path dir = base.resolve(key);
                    Files.createDirectories(dir);
                    Path file = dir.resolve("SESSION.md");
                    Files.writeString(file, md);

                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("file", file.toString());
                    m.put("key", key);
                    m.put("summary", StatusJson.str(f, "summary"));
                    m.put("comments", StatusJson.list(f, "comment", "comments").size());
                    m.put("attachments", StatusJson.list(f, "attachment").size());
                    m.put("issue_links", StatusJson.list(f, "issuelinks").size());
                    m.put("changelog_entries", StatusJson.list(issue, "changelog", "histories").size());
                    return m;
                });
    }

    private static String buildIssueMarkdown(String key, Object issue, Object f, Object rendered, String jiraBase) {
        StringBuilder sb = new StringBuilder();
        String summary = StatusJson.str(f, "summary");
        sb.append("# ").append(key).append(" — ").append(nvl(summary)).append("\n\n");

        // Header fields
        sb.append("**Status**: ").append(nvl(StatusJson.str(f, "status", "name")));
        sb.append(" · **Priority**: ").append(nvl(StatusJson.str(f, "priority", "name")));
        sb.append(" · **Type**: ").append(nvl(StatusJson.str(f, "issuetype", "name"))).append("  \n");
        sb.append("**Assignee**: ").append(nvl(displayName(StatusJson.at(f, "assignee"))));
        sb.append(" · **Reporter**: ").append(nvl(displayName(StatusJson.at(f, "reporter")))).append("  \n");
        sb.append("**Created**: ").append(isoDate(StatusJson.str(f, "created")));
        sb.append(" · **Updated**: ").append(isoDate(StatusJson.str(f, "updated")));
        String due = StatusJson.str(f, "duedate");
        if (due != null) sb.append(" · **Due**: ").append(due);
        sb.append("  \n");
        List<?> fixVersions = StatusJson.list(f, "fixVersions");
        if (!fixVersions.isEmpty()) {
            sb.append("**Fix Versions**: ")
              .append(fixVersions.stream().map(v -> StatusJson.str(v, "name")).filter(s -> s != null)
                      .reduce((a, b) -> a + ", " + b).orElse("")).append("  \n");
        }
        // Target release custom field
        String targetRelease = StatusJson.str(f, "customfield_10886", "name");
        if (targetRelease == null) targetRelease = StatusJson.str(f, "customfield_10886");
        if (targetRelease != null) sb.append("**Target Release**: ").append(targetRelease).append("  \n");
        List<?> labels = StatusJson.list(f, "labels");
        if (!labels.isEmpty()) {
            sb.append("**Labels**: ").append(labels.stream().map(Object::toString)
                    .reduce((a, b) -> a + ", " + b).orElse("")).append("  \n");
        }
        sb.append("**URL**: ").append(jiraBase).append("/browse/").append(key).append("\n\n");

        // Description
        sb.append("## Description\n\n");
        Object descRaw = StatusJson.at(f, "description");
        String descRendered = StatusJson.str(rendered, "description");
        String description = StatusJson.bodyText(descRaw);
        if (description.isEmpty() && descRendered != null) description = stripHtml(descRendered);
        sb.append(description.isEmpty() ? "*No description.*" : description).append("\n\n");

        // Issue links
        List<?> links = StatusJson.list(f, "issuelinks");
        if (!links.isEmpty()) {
            sb.append("## Issue Links\n\n");
            for (Object link : links) {
                Object type = StatusJson.at(link, "type");
                Object inward = StatusJson.at(link, "inwardIssue");
                Object outward = StatusJson.at(link, "outwardIssue");
                Object linked = inward != null ? inward : outward;
                String relation = inward != null ? StatusJson.str(type, "inward") : StatusJson.str(type, "outward");
                if (linked == null) continue;
                String lKey = StatusJson.str(linked, "key");
                String lTitle = StatusJson.str(linked, "fields", "summary");
                String lStatus = StatusJson.str(linked, "fields", "status", "name");
                sb.append("- **").append(nvl(relation)).append("** [").append(nvl(lKey)).append("](")
                  .append(jiraBase).append("/browse/").append(nvl(lKey)).append(") ")
                  .append(nvl(lTitle)).append(" — ").append(nvl(lStatus)).append("\n");
            }
            sb.append("\n");
        }

        // Subtasks
        List<?> subtasks = StatusJson.list(f, "subtasks");
        if (!subtasks.isEmpty()) {
            sb.append("## Subtasks\n\n");
            for (Object sub : subtasks) {
                String sKey = StatusJson.str(sub, "key");
                String sTitle = StatusJson.str(sub, "fields", "summary");
                String sStatus = StatusJson.str(sub, "fields", "status", "name");
                sb.append("- [").append(nvl(sKey)).append("](").append(jiraBase).append("/browse/").append(nvl(sKey))
                  .append(") ").append(nvl(sTitle)).append(" — ").append(nvl(sStatus)).append("\n");
            }
            sb.append("\n");
        }

        // Attachments
        List<?> attachments = StatusJson.list(f, "attachment");
        if (!attachments.isEmpty()) {
            sb.append("## Attachments\n\n");
            for (Object a : attachments) {
                String name = StatusJson.str(a, "filename");
                String size = formatBytes(StatusJson.str(a, "size"));
                String url = StatusJson.str(a, "content");
                String by = displayName(StatusJson.at(a, "author"));
                String date = isoDate(StatusJson.str(a, "created"));
                sb.append("- **").append(nvl(name)).append("** (").append(size).append(")")
                  .append(by != null ? " — by " + by : "")
                  .append(" — ").append(date);
                if (url != null) sb.append(" → [download](").append(url).append(")");
                sb.append("\n");
            }
            sb.append("\n");
        }

        // Extract GitHub / GitLab links from all text
        java.util.regex.Pattern prPattern = java.util.regex.Pattern.compile(
                "https?://(?:github\\.com/[\\w./-]+/(?:pull|issues)/\\d+|gitlab[.\\w]*/[\\w./-]+/-/merge_requests/\\d+)");
        java.util.LinkedHashSet<String> prLinks = new java.util.LinkedHashSet<>();
        addPrLinks(prLinks, prPattern, StatusJson.bodyText(StatusJson.at(f, "description")));
        for (Object c : StatusJson.list(f, "comment", "comments")) {
            addPrLinks(prLinks, prPattern, StatusJson.str(c, "body"));
        }
        if (!prLinks.isEmpty()) {
            sb.append("## Related Pull Requests / Merge Requests\n\n");
            prLinks.forEach(url -> sb.append("- ").append(url).append("\n"));
            sb.append("\n");
        }

        // Changelog — at the root of the issue object, not inside fields
        List<?> histories = StatusJson.list(issue, "changelog", "histories");
        if (!histories.isEmpty()) {
            sb.append("## Changelog\n\n");
            sb.append("| Date | Author | Field | Change |\n");
            sb.append("|------|--------|-------|--------|\n");
            for (Object h : histories) {
                String date = isoDate(StatusJson.str(h, "created"));
                String author = displayName(StatusJson.at(h, "author"));
                for (Object item : StatusJson.list(h, "items")) {
                    String field = StatusJson.str(item, "field");
                    String from = cap(StatusJson.str(item, "fromString"), 80);
                    String to   = cap(StatusJson.str(item, "toString"),   80);
                    sb.append("| ").append(nvl(date))
                      .append(" | ").append(nvl(author))
                      .append(" | ").append(nvl(field))
                      .append(" | ").append(nvl(from)).append(" → ").append(nvl(to))
                      .append(" |\n");
                }
            }
            sb.append("\n");
        }

        // Comments
        List<?> comments = StatusJson.list(f, "comment", "comments");
        sb.append("## Comments (").append(comments.size()).append(")\n\n");
        if (comments.isEmpty()) {
            sb.append("*No comments.*\n\n");
        } else {
            for (Object c : comments) {
                String author = displayName(StatusJson.at(c, "author"));
                String date = isoDate(StatusJson.str(c, "created"));
                String updated = StatusJson.str(c, "updated");
                String body = StatusJson.bodyText(StatusJson.at(c, "body"));
                if (body.isEmpty()) body = StatusJson.str(c, "body"); // raw fallback
                sb.append("### ").append(nvl(author)).append(" — ").append(nvl(date));
                if (updated != null && !updated.equals(StatusJson.str(c, "created"))) {
                    sb.append(" *(updated ").append(isoDate(updated)).append(")*");
                }
                sb.append("\n\n").append(body != null ? body : "*empty*").append("\n\n---\n\n");
            }
        }

        sb.append("*Gathered: ").append(java.time.LocalDate.now()).append(" · Source: ")
          .append(jiraBase).append("/browse/").append(key).append("*\n");
        return sb.toString();
    }

    private static void addPrLinks(java.util.Set<String> links, java.util.regex.Pattern p, String text) {
        if (text == null) return;
        java.util.regex.Matcher m = p.matcher(text);
        while (m.find()) links.add(m.group());
    }

    private static String displayName(Object user) {
        if (user == null) return null;
        String dn = StatusJson.str(user, "displayName");
        return dn != null ? dn : StatusJson.str(user, "name");
    }

    private static String isoDate(String s) {
        if (s == null) return "?";
        return s.length() >= 10 ? s.substring(0, 10) : s;
    }

    private static String formatBytes(String bytes) {
        if (bytes == null) return "?";
        try {
            long b = Long.parseLong(bytes);
            if (b < 1024) return b + " B";
            if (b < 1024 * 1024) return String.format("%.1f KB", b / 1024.0);
            return String.format("%.1f MB", b / (1024.0 * 1024));
        } catch (NumberFormatException e) {
            return bytes;
        }
    }

    private static String stripHtml(String html) {
        if (html == null) return "";
        return html.replaceAll("(?i)<br[^>]*>", "\n")
                   .replaceAll("(?i)<p[^>]*>", "\n")
                   .replaceAll("(?i)<li[^>]*>", "\n- ")
                   .replaceAll("<[^>]+>", "")
                   .replaceAll("&amp;", "&").replaceAll("&lt;", "<")
                   .replaceAll("&gt;", ">").replaceAll("&quot;", "\"").replaceAll("&nbsp;", " ")
                   .replaceAll("\n{3,}", "\n\n").strip();
    }

    private static String nvl(String s) { return s != null ? s : "?"; }

    private static String cap(String s, int max) {
        if (s == null) return null;
        String oneLine = s.replaceAll("\\s+", " ").strip();
        return oneLine.length() <= max ? oneLine : oneLine.substring(0, max - 1) + "…";
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private static StatusConfig loadConfig(ToolArgs args) throws IOException {
        Path configFile = args.has("config") ? ToolArgs.path(args.require("config"))
                : StatusConfig.defaultFile();
        try {
            return StatusConfig.load(configFile);
        } catch (IOException e) {
            throw new ToolException("Cannot read " + configFile + ": " + e.getMessage());
        }
    }

    private static Path todoBase(ToolArgs args, StatusConfig config) {
        if (args.has("todo_dir")) return ToolArgs.path(args.require("todo_dir"));
        return config.todoDir != null ? config.todoDir : StatusConfig.defaultTodoDir();
    }

    private static Set<String> filterKinds(ToolArgs args) {
        return args.has("sources") ? Set.copyOf(args.strings("sources"))
                : Set.of("jira", "github", "gitlab");
    }

    private static ToolException noInstances(StatusConfig config) {
        return new ToolException("Nothing configured: write " + config.file + " like\n" + StatusConfig.EXAMPLE
                + "\nand set the named token variables in the MCP server's environment.");
    }

    private static List<ItemEvents> fetchAll(List<StatusConfig.Instance> instances,
            Instant from, Instant to, int max, Map<String, String> sources, ToolArgs args) {
        Map<String, CompletableFuture<List<ItemEvents>>> futures = new LinkedHashMap<>();
        for (StatusConfig.Instance i : instances) {
            futures.put(i.kind() + " " + i.name(), CompletableFuture.supplyAsync(() -> {
                try {
                    return StatusSources.fetch(i, from, to, max);
                } catch (Exception e) {
                    throw new java.util.concurrent.CompletionException(e);
                }
            }));
        }
        List<ItemEvents> items = new ArrayList<>();
        int answered = 0;
        for (Map.Entry<String, CompletableFuture<List<ItemEvents>>> e : futures.entrySet()) {
            args.progress(answered++, futures.size(), "reading " + e.getKey());
            try {
                List<ItemEvents> got = e.getValue().get(90, TimeUnit.SECONDS);
                sources.put(e.getKey(), "ok, " + got.size() + " item(s)");
                items.addAll(got);
            } catch (java.util.concurrent.ExecutionException ex) {
                Throwable c = ex.getCause() instanceof java.util.concurrent.CompletionException ce
                        && ce.getCause() != null ? ce.getCause() : ex.getCause();
                sources.put(e.getKey(), "error: " + (c != null ? c.getMessage() : ex.getMessage()));
            } catch (java.util.concurrent.TimeoutException ex) {
                sources.put(e.getKey(), "error: no answer within 90s");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                sources.put(e.getKey(), "error: interrupted");
            }
        }
        return items;
    }

    private static List<ItemEvents> fetchAllCurrentState(List<StatusConfig.Instance> instances,
            Instant now, int max, Map<String, String> sources, ToolArgs args) {
        Map<String, CompletableFuture<List<ItemEvents>>> futures = new LinkedHashMap<>();
        for (StatusConfig.Instance i : instances) {
            futures.put(i.kind() + " " + i.name(), CompletableFuture.supplyAsync(() -> {
                try {
                    return StatusSources.fetchCurrentState(i, now, max);
                } catch (Exception e) {
                    throw new java.util.concurrent.CompletionException(e);
                }
            }));
        }
        List<ItemEvents> items = new ArrayList<>();
        int answered = 0;
        for (Map.Entry<String, CompletableFuture<List<ItemEvents>>> e : futures.entrySet()) {
            args.progress(answered++, futures.size(), "reading " + e.getKey());
            try {
                List<ItemEvents> got = e.getValue().get(90, TimeUnit.SECONDS);
                sources.put(e.getKey(), "ok, " + got.size() + " item(s)");
                items.addAll(got);
            } catch (java.util.concurrent.ExecutionException ex) {
                Throwable c = ex.getCause() instanceof java.util.concurrent.CompletionException ce
                        && ce.getCause() != null ? ce.getCause() : ex.getCause();
                sources.put(e.getKey(), "error: " + (c != null ? c.getMessage() : ex.getMessage()));
            } catch (java.util.concurrent.TimeoutException ex) {
                sources.put(e.getKey(), "error: no answer within 90s");
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                sources.put(e.getKey(), "error: interrupted");
            }
        }
        return items;
    }

    private static String buildBriefDigest(List<ItemEvents> items,
            Map<String, String> sources, Instant from, Instant to) {
        StringBuilder sb = new StringBuilder("# Status — ")
                .append(StatusDigest.age(from)).append(" ago to now\n\n");
        sb.append(items.size()).append(" item(s) with activity.");
        long action = items.stream().filter(w -> !w.closed()
                && StatusDigest.classifyItem(w) == StatusDigest.Classification.ACTION).count();
        if (action > 0) sb.append(' ').append(action).append(" need your attention.");
        sb.append('\n');
        return sb.toString();
    }

    private static Map<String, Object> itemView(ItemEvents w) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", w.id());
        m.put("source", w.source() + " " + w.instance());
        m.put("title", w.title());
        m.put("url", w.url());
        m.put("state", w.state());
        m.put("closed", w.closed());
        m.put("event_count", w.events().size());
        if (!w.events().isEmpty()) {
            m.put("events", w.events().stream().limit(5).map(e -> {
                Map<String, Object> em = new LinkedHashMap<>();
                em.put("kind", e.kind());
                em.put("actor", e.actor());
                em.put("by_me", e.byMe());
                em.put("at", e.at() != null ? e.at().toString() : null);
                em.put("summary", e.summary());
                em.put("url", e.url());
                return em;
            }).toList());
        }
        return m;
    }

    private static Map<String, Object> itemRow(ItemEvents w) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("item", w.id());
        r.put("title", w.title());
        r.put("state", w.state());
        r.put("events", w.events().size());
        r.put("action", StatusDigest.classifyItem(w).name());
        return r;
    }
}
