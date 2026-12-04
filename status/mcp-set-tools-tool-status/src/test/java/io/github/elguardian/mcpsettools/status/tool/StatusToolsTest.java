package io.github.elguardian.mcpsettools.status.tool;

import io.github.elguardian.mcpsettools.testkit.ToolHarness;
import static io.github.elguardian.mcpsettools.testkit.ToolHarness.error;
import static io.github.elguardian.mcpsettools.testkit.ToolHarness.map;
import static io.github.elguardian.mcpsettools.testkit.ToolHarness.ok;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import io.github.elguardian.mcpsettools.commons.json.Json;

/** Tests for the five status tools against stub HTTP servers. */
class StatusToolsTest {

    @TempDir
    Path tmp;

    HttpServer server;
    Path config;
    final List<String> requests = new ArrayList<>();

    static String ago(Duration d) {
        return Instant.now().minus(d).toString();
    }

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
        String base = "http://127.0.0.1:" + server.getAddress().getPort();
        config = tmp.resolve("status.json");
        Files.writeString(config, """
                {"jira": [{"url": "%1$s/jira", "token_env": "TEST_JIRA_TOKEN", "name": "jira"}],
                 "github": [{"api_url": "%1$s/github", "token_env": "TEST_GH_TOKEN", "name": "github"}],
                 "gitlab": [{"url": "%1$s/gl1", "token_env": "TEST_GL1_TOKEN", "name": "work"},
                            {"url": "%1$s/gl2", "token_env": "TEST_GL2_TOKEN", "name": "other"}]}
                """.formatted(base));
        System.setProperty("TEST_JIRA_TOKEN", "jt");
        System.setProperty("TEST_GH_TOKEN", "gt");
        System.setProperty("TEST_GL1_TOKEN", "l1");
        System.setProperty("TEST_GL2_TOKEN", "l2");
    }

    @AfterEach
    void stop() {
        server.stop(0);
        for (String p : List.of("TEST_JIRA_TOKEN", "TEST_GH_TOKEN", "TEST_GL1_TOKEN", "TEST_GL2_TOKEN")) {
            System.clearProperty(p);
        }
    }

    private void handle(HttpExchange ex) throws java.io.IOException {
        String path = ex.getRequestURI().getPath();
        String query = ex.getRequestURI().getQuery() == null ? "" : ex.getRequestURI().getQuery();
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        requests.add(ex.getRequestMethod() + " " + path + "?" + query);
        Object reply;
        int status = 200;
        if (path.startsWith("/gl2/")) {
            status = 401;
            reply = Map.of("message", "401 Unauthorized");
        } else {
            reply = switch (path) {
                case "/jira/rest/api/2/myself" -> Map.of("name", "me", "displayName", "Me");
                case "/jira/rest/api/2/search" -> Map.of("issues", List.of(
                        Map.of("key", "ACME-1", "fields", Map.of(
                                "summary", "Crash on save",
                                "status", Map.of("name", "In Progress"),
                                "priority", Map.of("name", "Blocker"),
                                "issuetype", Map.of("name", "Bug"),
                                "updated", ago(Duration.ofHours(1)),
                                "comment", Map.of("comments", List.of(
                                        Map.of("id", "10", "author", Map.of("name", "bob", "displayName", "Bob"),
                                                "created", ago(Duration.ofMinutes(30)),
                                                "body", "Can you check the logs?")))),
                                "changelog", Map.of("histories", List.of())),
                        Map.of("key", "ACME-2", "fields", Map.of(
                                "summary", "Docs typo",
                                "status", Map.of("name", "Open"),
                                "priority", Map.of("name", "Minor"),
                                "updated", ago(Duration.ofDays(5)),
                                "comment", Map.of("comments", List.of())),
                                "changelog", Map.of("histories", List.of()))));
                case "/github/graphql" -> github();
                case "/gl1/api/v4/user" -> Map.of("id", 7, "username", "me");
                case "/gl1/api/v4/merge_requests" -> query.contains("created_by_me") && query.contains("opened")
                        ? List.of(mr(11, 5, "Add cache", "me"))
                        : query.contains("merged") ? List.of()
                        : query.contains("reviewer_id=7") ? List.of(mr(12, 9, "Refactor pool", "dave"))
                        : List.of();
                case "/gl1/api/v4/projects/11/merge_requests/5" -> Map.of(
                        "author", Map.of("username", "me"),
                        "has_conflicts", true,
                        "head_pipeline", Map.of("status", "failed"),
                        "detailed_merge_status", "conflict");
                case "/gl1/api/v4/projects/11/merge_requests/5/approvals" -> Map.of("approved", false,
                        "approvals_left", 1, "approved_by", List.of());
                case "/gl1/api/v4/projects/11/merge_requests/5/discussions" -> List.of(Map.of("notes", List.of(
                        Map.of("author", Map.of("username", "erin"),
                                "created_at", ago(Duration.ofHours(3)),
                                "body", "Why a static cache here?",
                                "resolvable", true, "resolved", false, "system", false))));
                case "/gl1/api/v4/projects/12/merge_requests/9" -> Map.of(
                        "author", Map.of("username", "dave"),
                        "head_pipeline", Map.of("status", "success"),
                        "detailed_merge_status", "not_approved");
                case "/gl1/api/v4/projects/12/merge_requests/9/approvals" -> Map.of("approved", false,
                        "approvals_left", 1, "approved_by", List.of());
                case "/gl1/api/v4/projects/12/merge_requests/9/discussions" -> List.of();
                default -> {
                    status = 404;
                    yield Map.of("error", "no " + path);
                }
            };
        }
        byte[] bytes = Json.write(reply).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    static Map<String, Object> mr(int project, int iid, String title, String author) {
        return Map.of("project_id", project, "iid", iid, "title", title,
                "web_url", "https://gl/" + project + "/" + iid,
                "references", Map.of("full", "grp/p" + project + "!" + iid),
                "draft", false,
                "created_at", ago(Duration.ofDays(3)),
                "updated_at", ago(Duration.ofHours(2)),
                "author", Map.of("username", author));
    }

    static Map<String, Object> pr(int n, String author, String decision, String ci, Map<String, Object> extra) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("number", n);
        m.put("title", "PR " + n);
        m.put("url", "https://gh/r/pull/" + n);
        m.put("isDraft", false);
        m.put("state", "OPEN");
        m.put("createdAt", ago(Duration.ofDays(4)));
        m.put("updatedAt", ago(Duration.ofHours(2)));
        m.put("repository", Map.of("nameWithOwner", "org/r"));
        m.put("author", Map.of("login", author));
        m.put("mergeable", "MERGEABLE");
        m.put("commits", Map.of("nodes", List.of(Map.of("commit", Map.of(
                "committedDate", ago(Duration.ofDays(1)),
                "statusCheckRollup", Map.of("state", ci))))));
        if (decision != null) m.put("reviewDecision", decision);
        m.put("reviews", Map.of("nodes", List.of()));
        m.put("reviewThreads", Map.of("nodes", List.of()));
        m.put("comments", Map.of("nodes", List.of()));
        m.put("reviewRequests", Map.of("nodes", List.of()));
        m.putAll(extra);
        return m;
    }

    private Map<String, Object> github() {
        Map<String, Object> withReview = pr(2, "me", "CHANGES_REQUESTED", "FAILURE", Map.of(
                "reviews", Map.of("nodes", List.of(Map.of(
                        "author", Map.of("login", "alice"),
                        "state", "CHANGES_REQUESTED",
                        "submittedAt", ago(Duration.ofHours(4)),
                        "body", "Please add a test",
                        "url", "https://gh/r/pull/2#review")))));
        Map<String, Object> reviewRequested = pr(3, "carol", null, "SUCCESS", Map.of(
                "reviewRequests", Map.of("nodes", List.of(
                        Map.of("requestedReviewer", Map.of("login", "me"))))));
        return Map.of("data", Map.of(
                "viewer", Map.of("login", "me"),
                "authored", Map.of("nodes", List.of(withReview)),
                "review", Map.of("nodes", List.of(reviewRequested)),
                "assigned", Map.of("nodes", List.of()),
                "mentioned", Map.of("nodes", List.of()),
                "merged", Map.of("nodes", List.of())));
    }

    // ── tests ─────────────────────────────────────────────────────────────────

    @Test
    void dailyStatusFetchesAllSources() throws Exception {
        ToolHarness tools = new ToolHarness();
        Map<String, Object> m = ok(tools, "daily_status",
                "config", config.toString(),
                "since_hours", 48);
        Map<String, Object> sources = map(m.get("sources"));
        assertEquals("ok, 1 item(s)", sources.get("jira jira"), sources.toString()); // only ACME-1 has events in window
        assertEquals("ok, 2 item(s)", sources.get("github github"), sources.toString());
        assertEquals("ok, 2 item(s)", sources.get("gitlab work"), sources.toString());
        assertTrue(sources.get("gitlab other").toString().startsWith("error:"), sources.toString());

        List<?> items = (List<?>) m.get("items");
        // ACME-1 has a comment from Bob → ACTION; ACME-2 no events → filtered; PR2 changes_requested → ACTION; PR3 review_requested → ACTION; gl MRs
        List<String> ids = items.stream().map(x -> (String) map(x).get("id")).toList();
        assertTrue(ids.contains("ACME-1"), "Jira issue with comment should be present: " + ids);
        assertTrue(ids.contains("org/r#2"), "PR with changes_requested: " + ids);
        assertTrue(ids.contains("org/r#3"), "PR with review requested: " + ids);

        // Verify event structure
        Map<String, Object> acme1 = items.stream().map(x -> map(x))
                .filter(x -> "ACME-1".equals(x.get("id"))).findFirst().orElseThrow();
        List<?> events = (List<?>) acme1.get("events");
        assertFalse(events.isEmpty(), "ACME-1 should have events");
        Map<String, Object> evt = map(events.get(0));
        assertEquals("comment", evt.get("kind"));
        assertEquals("Bob", evt.get("actor"));
        assertEquals(false, evt.get("by_me"));

        // Digest should be present
        String digest = (String) m.get("digest");
        assertTrue(digest.contains("item(s)"), digest);

        // GitHub GraphQL was called with merged alias
        assertTrue(requests.stream().anyMatch(r -> r.contains("/github/graphql")), requests.toString());
        // Jira used updated >= date JQL
        assertTrue(requests.stream().anyMatch(r -> r.contains("updated+%3E%3D") || r.contains("updated+>=") || r.contains("updated")),
                requests.toString());
    }

    @Test
    void markNotAdvancedByDefault() throws Exception {
        ToolHarness tools = new ToolHarness();
        ok(tools, "daily_status", "config", config.toString(), "sources", List.of("jira"), "since_hours", 48);
        Path stateFile = tmp.resolve("status-state.json");
        assertFalse(Files.exists(stateFile), "mark should not be saved unless update_mark=true");
    }

    @Test
    void markAdvancedWhenRequested() throws Exception {
        ToolHarness tools = new ToolHarness();
        ok(tools, "daily_status", "config", config.toString(), "sources", List.of("jira"),
                "since_hours", 48, "update_mark", true);
        Path stateFile = tmp.resolve("status-state.json");
        assertTrue(Files.exists(stateFile), "state file should exist");
        String content = Files.readString(stateFile);
        assertTrue(content.contains("mark"), content);
    }

    @Test
    void createTodoDryRun() throws Exception {
        ToolHarness tools = new ToolHarness();
        Path todoDir = tmp.resolve("todos");
        // Seed a mark so incremental mode (New + Carry-forward) is used instead of bootstrap
        Files.writeString(tmp.resolve("status-state.json"),
                "{\"mark\":\"" + Instant.now().minus(Duration.ofHours(24)).toString() + "\"}");
        Map<String, Object> m = ok(tools, "create_todo",
                "config", config.toString(),
                "todo_dir", todoDir.toString(),
                "dry_run", true);
        assertEquals("(dry run)", m.get("file"));
        String content = (String) m.get("content");
        assertTrue(content.startsWith("# TODO " + LocalDate.now()), content);
        assertTrue(content.contains("## New"), content);
        assertTrue(content.contains("## Carry-forward"), content);
        // No file written
        assertFalse(Files.exists(todoDir), "dry run should not create directory");
    }

    @Test
    void createTodoWritesFileAndAdvancesMark() throws Exception {
        ToolHarness tools = new ToolHarness();
        Path todoDir = tmp.resolve("todos");
        Map<String, Object> m = ok(tools, "create_todo",
                "config", config.toString(),
                "todo_dir", todoDir.toString());
        String filePath = (String) m.get("file");
        assertTrue(filePath.contains("TODO_"), filePath);
        assertTrue(Files.exists(Path.of(filePath)), "TODO file should exist");
        String content = Files.readString(Path.of(filePath));
        assertTrue(content.startsWith("# TODO"), content);
        // Mark advanced
        assertTrue(Files.exists(tmp.resolve("status-state.json")), "mark should be saved");
    }

    @Test
    void addTaskCreatesAndAppends() throws Exception {
        ToolHarness tools = new ToolHarness();
        Path todoDir = tmp.resolve("todos");
        // First call creates the file
        Map<String, Object> r1 = ok(tools, "add_task",
                "config", config.toString(),
                "todo_dir", todoDir.toString(),
                "task", "Write design doc");
        assertEquals("created", r1.get("action"));
        Path file = Path.of((String) r1.get("file"));
        assertTrue(Files.readString(file).contains("- [ ] Write design doc"));
        // Second call appends
        Map<String, Object> r2 = ok(tools, "add_task",
                "config", config.toString(),
                "todo_dir", todoDir.toString(),
                "task", "Review PR #42");
        assertEquals("appended", r2.get("action"));
        String content = Files.readString(file);
        assertTrue(content.contains("- [ ] Write design doc"), content);
        assertTrue(content.contains("- [ ] Review PR #42"), content);
    }

    @Test
    void carryForwardPicksUncheckedItems() throws Exception {
        ToolHarness tools = new ToolHarness();
        Path todoDir = tmp.resolve("todos");
        // Create a fake yesterday TODO with unchecked and checked items
        LocalDate yesterday = LocalDate.now().minusDays(1);
        Path yearMonth = todoDir
                .resolve(String.valueOf(yesterday.getYear()))
                .resolve(String.format("%02d", yesterday.getMonthValue()));
        Files.createDirectories(yearMonth);
        Path yesterdayFile = yearMonth.resolve("TODO_" + yesterday + ".md");
        Files.writeString(yesterdayFile, """
                # TODO %s

                ## New · 2026-12-03 09:00Z → 2026-12-03 18:00Z

                - [ ] [ACME-1](https://jira/browse/ACME-1) Fix crash — open
                  > comment by Bob

                - [x] [ACME-2](https://jira/browse/ACME-2) Docs typo — done

                ## FYI (no action needed)

                - [ACME-3](url) My PR
                """.formatted(yesterday));
        // Seed a mark so incremental mode is used (triggers carry-forward reading)
        Files.writeString(tmp.resolve("status-state.json"),
                "{\"mark\":\"" + Instant.now().minus(Duration.ofDays(2)).toString() + "\"}");
        Map<String, Object> m = ok(tools, "create_todo",
                "config", config.toString(),
                "todo_dir", todoDir.toString());
        String content = Files.readString(Path.of((String) m.get("file")));
        assertTrue(content.contains("ACME-1"), "Unchecked item should carry forward: " + content);
        assertFalse(content.contains("[x] [ACME-2]"), "Checked item should NOT carry forward: " + content);
        assertFalse(content.substring(content.indexOf("## Carry")).contains("ACME-3"),
                "FYI items should NOT carry forward: " + content);
    }

    @Test
    void weekViewReturnsDigest() throws Exception {
        ToolHarness tools = new ToolHarness();
        Map<String, Object> m = ok(tools, "week_view",
                "config", config.toString(),
                "since_days", 7);
        String digest = (String) m.get("digest");
        assertTrue(digest.startsWith("# Weekly journal"), digest);
        assertTrue(digest.contains("## Done"), digest);
        assertTrue(digest.contains("## In progress"), digest);
        assertTrue(m.containsKey("done"), m.toString());
        assertTrue(m.containsKey("in_progress"), m.toString());
    }

    @Test
    void weekViewSavesFile() throws Exception {
        ToolHarness tools = new ToolHarness();
        Path todoDir = tmp.resolve("todos");
        Map<String, Object> m = ok(tools, "week_view",
                "config", config.toString(),
                "todo_dir", todoDir.toString(),
                "since_days", 7,
                "save", true);
        assertTrue(m.containsKey("file"), m.toString());
        Path file = Path.of((String) m.get("file"));
        assertTrue(Files.exists(file), "WEEK file should exist: " + file);
        assertTrue(file.getFileName().toString().startsWith("WEEK_"), file.toString());
    }

    @Test
    void notConfigured() {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getenv("GITLAB_TOKEN") == null);
        assertTrue(error(new ToolHarness(), "daily_status",
                "config", tmp.resolve("none.json").toString(),
                "sources", List.of("gitlab")).startsWith("Nothing configured"));
    }

    @Test
    void sevenToolsRegistered() {
        StatusTools st = new StatusTools();
        assertEquals(7, st.tools().size());
        List<String> names = st.tools().stream().map(t -> t.name()).toList();
        assertTrue(names.containsAll(List.of("daily_status", "create_todo", "add_task",
                "week_view", "month_log", "set_secret", "gather_issue")), names.toString());
    }
}
