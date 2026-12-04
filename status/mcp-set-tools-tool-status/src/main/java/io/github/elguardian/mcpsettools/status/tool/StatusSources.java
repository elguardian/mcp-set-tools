package io.github.elguardian.mcpsettools.status.tool;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import io.github.elguardian.mcpsettools.connectors.GitHubApi;
import io.github.elguardian.mcpsettools.connectors.GitLabApi;
import io.github.elguardian.mcpsettools.connectors.JiraApi;

/** Fetches events from Jira, GitHub and GitLab for a given time window [from, to]. */
final class StatusSources {

    private StatusSources() {}

    // ── entry point ──────────────────────────────────────────────────────────

    static List<ItemEvents> fetch(StatusConfig.Instance i, Instant from, Instant to, int max)
            throws IOException, InterruptedException {
        if (i.token() == null) {
            throw new IOException("no token: set " + i.tokenEnv() + " in the MCP server's environment");
        }
        return switch (i.kind()) {
            case "jira" -> jira(i, from, to, max);
            case "github" -> github(i, from, to, max);
            default -> gitlab(i, from, to, max);
        };
    }

    // ── Jira ─────────────────────────────────────────────────────────────────

    private static List<ItemEvents> jira(StatusConfig.Instance i, Instant from, Instant to, int max)
            throws IOException, InterruptedException {
        JiraApi api = new JiraApi(i.url(), i.token(), i.user(), i.name());
        Object me = api.myself();
        List<String> myIds = new ArrayList<>();
        for (String k : List.of("name", "key", "accountId", "emailAddress")) {
            if (StatusJson.str(me, k) != null) myIds.add(StatusJson.str(me, k));
        }
        String sinceDate = from.toString().substring(0, 10);
        String jql = i.jql() != null ? i.jql()
                : "assignee = currentUser() AND updated >= \"" + sinceDate + "\" ORDER BY updated DESC";
        Object body = api.search(jql, max,
                "summary,status,priority,issuetype,duedate,updated,created,comment", "changelog");
        List<ItemEvents> items = new ArrayList<>();
        for (Object issue : StatusJson.list(body, "issues")) {
            String key = StatusJson.str(issue, "key");
            Object f = StatusJson.at(issue, "fields");
            List<Event> events = new ArrayList<>();
            // Changelog → state_change and field_change events
            for (Object history : StatusJson.list(issue, "changelog", "histories")) {
                Instant at = StatusJson.time(StatusJson.at(history, "created"));
                if (!inWindow(at, from, to)) continue;
                Object author = StatusJson.at(history, "author");
                String actor = StatusJson.str(author, "displayName");
                boolean byMe = isMe(myIds, author);
                for (Object item : StatusJson.list(history, "items")) {
                    String field = StatusJson.str(item, "field");
                    String fromVal = StatusJson.str(item, "fromString");
                    String toVal = StatusJson.str(item, "toString");
                    if ("status".equalsIgnoreCase(field)) {
                        events.add(Event.withExtra(Event.STATE_CHANGE, actor, byMe, at,
                                nvl(fromVal) + " → " + nvl(toVal), null,
                                map2("from_state", fromVal, "to_state", toVal)));
                    } else {
                        events.add(Event.withExtra(Event.FIELD_CHANGE, actor, byMe, at,
                                nvl(field) + ": " + nvl(fromVal) + " → " + nvl(toVal), null,
                                map2("field_name", field, "from_value", fromVal, "to_value", toVal)));
                    }
                }
            }
            // Comments
            for (Object c : StatusJson.list(f, "comment", "comments")) {
                Instant at = StatusJson.time(StatusJson.at(c, "created"));
                if (!inWindow(at, from, to)) continue;
                Object author = StatusJson.at(c, "author");
                String actor = StatusJson.str(author, "displayName");
                boolean byMe = isMe(myIds, author);
                String commentId = StatusJson.str(c, "id");
                String commentUrl = commentId != null
                        ? i.url() + "/browse/" + key + "?focusedCommentId=" + commentId : null;
                events.add(Event.withUrl(Event.COMMENT, actor, byMe, at,
                        StatusJson.excerpt(StatusJson.str(c, "body")), commentUrl));
            }
            if (events.isEmpty()) continue;
            events.sort((a, b) -> compareInstants(a.at(), b.at()));
            String state = StatusJson.str(f, "status", "name");
            items.add(new ItemEvents("jira", i.name(), key,
                    StatusJson.str(f, "summary"),
                    i.url() + "/browse/" + key,
                    state != null ? state : "unknown",
                    events));
        }
        return items;
    }

    private static boolean isMe(List<String> myIds, Object author) {
        if (author == null) return false;
        return myIds.stream().anyMatch(id ->
                id.equals(StatusJson.str(author, "name")) ||
                id.equals(StatusJson.str(author, "key")) ||
                id.equals(StatusJson.str(author, "accountId")));
    }

    // ── GitHub ────────────────────────────────────────────────────────────────

    private static final String GITHUB_QUERY = """
            query($q1: String!, $q2: String!, $q3: String!, $q4: String!, $qMerged: String!) {
              viewer { login }
              authored: search(query: $q1, type: ISSUE, first: 50) { ...prs }
              review:   search(query: $q2, type: ISSUE, first: 50) { ...prs }
              assigned: search(query: $q3, type: ISSUE, first: 50) { ...prs }
              mentioned:search(query: $q4, type: ISSUE, first: 50) { ...prs }
              merged:   search(query: $qMerged, type: ISSUE, first: 50) {
                nodes { ... on PullRequest {
                  number title url mergedAt repository { nameWithOwner }
                  author { login }
                } }
              }
            }
            fragment prs on SearchResultItemConnection {
              nodes { ... on PullRequest {
                number title url isDraft createdAt updatedAt state mergedAt
                repository { nameWithOwner }
                author { login }
                reviewDecision mergeable
                commits(last: 1) { nodes { commit { committedDate statusCheckRollup { state
                  contexts(last: 20) { nodes {
                    ... on CheckRun { conclusion detailsUrl }
                    ... on StatusContext { state targetUrl }
                  } }
                } } } }
                reviews(last: 50) { nodes { author { login } state submittedAt body url } }
                reviewThreads(last: 50) { nodes { isResolved
                  comments(last: 1) { nodes { author { login } createdAt body url
                    path startLine } } } }
                comments(last: 30) { nodes { author { login } createdAt body url } }
                reviewRequests(first: 20) { nodes { requestedReviewer { ... on User { login } } } }
              } }
            }""";

    private static List<ItemEvents> github(StatusConfig.Instance i, Instant from, Instant to, int max)
            throws IOException, InterruptedException {
        String sinceDate = LocalDate.ofInstant(from, ZoneOffset.UTC).toString();
        String base = "is:open is:pr archived:false ";
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("q1", base + "author:@me updated:>=" + sinceDate);
        vars.put("q2", base + "review-requested:@me updated:>=" + sinceDate);
        vars.put("q3", base + "assignee:@me updated:>=" + sinceDate);
        vars.put("q4", base + "mentions:@me updated:>=" + sinceDate);
        vars.put("qMerged", "is:pr author:@me merged:>=" + sinceDate + " archived:false");
        Object data = new GitHubApi(i.url(), i.token(), i.name()).query(GITHUB_QUERY, vars);
        String me = StatusJson.str(data, "viewer", "login");
        Map<String, ItemEvents.Builder> byUrl = new LinkedHashMap<>();
        for (String alias : List.of("authored", "review", "assigned", "mentioned")) {
            for (Object pr : StatusJson.list(data, alias, "nodes")) {
                String url = StatusJson.str(pr, "url");
                if (url == null || ignored(i, StatusJson.str(pr, "repository", "nameWithOwner"))) continue;
                byUrl.computeIfAbsent(url, u -> githubItemBuilder(i, pr, me, from, to));
            }
        }
        // Merged PRs
        for (Object pr : StatusJson.list(data, "merged", "nodes")) {
            String url = StatusJson.str(pr, "url");
            if (url == null || ignored(i, StatusJson.str(pr, "repository", "nameWithOwner"))) continue;
            if (!byUrl.containsKey(url)) {
                String repo = StatusJson.str(pr, "repository", "nameWithOwner");
                String id = repo + "#" + StatusJson.str(pr, "number");
                Instant mergedAt = StatusJson.time(StatusJson.at(pr, "mergedAt"));
                List<Event> events = new ArrayList<>();
                if (mergedAt != null && inWindow(mergedAt, from, to)) {
                    String mergedBy = StatusJson.str(pr, "author", "login");
                    events.add(Event.withExtra(Event.MERGE, mergedBy, me != null && me.equals(mergedBy),
                            mergedAt, "merged", url, map2("merged_by", mergedBy)));
                }
                byUrl.put(url, new ItemEvents.Builder("github", i.name(), id,
                        StatusJson.str(pr, "title"), url, "merged", events));
            }
        }
        List<ItemEvents> result = byUrl.values().stream().map(ItemEvents.Builder::build).toList();
        return result.size() > max ? result.subList(0, max) : result;
    }

    private static ItemEvents.Builder githubItemBuilder(StatusConfig.Instance i, Object pr,
            String me, Instant from, Instant to) {
        return githubItemBuilder(i, pr, me, from, to, false);
    }

    private static ItemEvents.Builder githubItemBuilder(StatusConfig.Instance i, Object pr,
            String me, Instant from, Instant to, boolean bootstrap) {
        String repo = StatusJson.str(pr, "repository", "nameWithOwner");
        String id = repo + "#" + StatusJson.str(pr, "number");
        boolean draft = StatusJson.bool(pr, "isDraft");
        String prState = "MERGED".equals(StatusJson.str(pr, "state")) ? "merged"
                : draft ? "draft" : "open";
        List<Event> events = new ArrayList<>();
        // Reviews
        for (Object rv : StatusJson.list(pr, "reviews", "nodes")) {
            Instant at = StatusJson.time(StatusJson.at(rv, "submittedAt"));
            if (!inWindow(at, from, to)) continue;
            String who = StatusJson.str(rv, "author", "login");
            boolean byMe = me != null && me.equals(who);
            String rvState = StatusJson.str(rv, "state");
            String reviewState = rvState == null ? "commented" : rvState.toLowerCase();
            events.add(Event.withExtra(Event.REVIEW, who, byMe, at, reviewState,
                    StatusJson.str(rv, "url"), map2("review_state", reviewState)));
        }
        // PR-level comments
        for (Object c : StatusJson.list(pr, "comments", "nodes")) {
            Instant at = StatusJson.time(StatusJson.at(c, "createdAt"));
            if (!inWindow(at, from, to)) continue;
            String who = StatusJson.str(c, "author", "login");
            events.add(Event.withUrl(Event.COMMENT, who, me != null && me.equals(who), at,
                    StatusJson.excerpt(StatusJson.str(c, "body")), StatusJson.str(c, "url")));
        }
        // Review thread inline comments
        for (Object t : StatusJson.list(pr, "reviewThreads", "nodes")) {
            boolean resolved = StatusJson.bool(t, "isResolved");
            for (Object c : StatusJson.list(t, "comments", "nodes")) {
                Instant at = StatusJson.time(StatusJson.at(c, "createdAt"));
                String who = StatusJson.str(c, "author", "login");
                boolean byMe = me != null && me.equals(who);
                if (bootstrap) {
                    // Bootstrap: show last comment of unresolved threads where others are waiting on me
                    if (resolved || byMe) continue;
                } else {
                    if (!inWindow(at, from, to)) continue;
                }
                String path = StatusJson.str(c, "path");
                String line = StatusJson.str(c, "startLine");
                Map<String, String> extra = new LinkedHashMap<>();
                if (path != null) extra.put("file", path);
                if (line != null) extra.put("line", line);
                events.add(new Event(Event.INLINE_COMMENT, who, byMe,
                        at != null ? at : from,
                        StatusJson.excerpt(StatusJson.str(c, "body")),
                        StatusJson.str(c, "url"), extra));
            }
        }
        // CI rollup and push
        List<?> commits = StatusJson.list(pr, "commits", "nodes");
        if (!commits.isEmpty()) {
            Object c = StatusJson.at(commits.get(0), "commit");
            Instant pushedAt = StatusJson.time(StatusJson.at(c, "committedDate"));
            if (pushedAt != null && inWindow(pushedAt, from, to)) {
                events.add(Event.withExtra(Event.PUSH, me, true, pushedAt, "pushed commits",
                        null, map2("branch", "HEAD")));
            }
            String rollup = StatusJson.str(c, "statusCheckRollup", "state");
            if (rollup != null) {
                String ciState = switch (rollup) {
                    case "SUCCESS" -> "success";
                    case "FAILURE", "ERROR" -> "failure";
                    default -> "pending";
                };
                Instant ciAt = pushedAt != null ? pushedAt : from;
                String ciUrl = ciContextUrl(StatusJson.list(c, "statusCheckRollup", "contexts", "nodes"), ciState);
                events.add(Event.withExtra(Event.CI_UPDATE, "CI", false, ciAt, "CI: " + ciState,
                        ciUrl, map2("ci_state", ciState, "ci_url", ciUrl)));
            }
        }
        // Review requests targeting me
        for (Object rr : StatusJson.list(pr, "reviewRequests", "nodes")) {
            String requested = StatusJson.str(rr, "requestedReviewer", "login");
            if (me != null && me.equals(requested)) {
                events.add(Event.withExtra(Event.REVIEW_REQUEST, "requester", false, from,
                        "review requested from you", null, map2("requested_from", me)));
            }
        }
        events.sort((a, b) -> compareInstants(a.at(), b.at()));
        return new ItemEvents.Builder("github", i.name(), id,
                StatusJson.str(pr, "title"), StatusJson.str(pr, "url"), prState, events);
    }

    /** Returns the URL of the first relevant check context: failing context for failures, any for success. */
    private static String ciContextUrl(List<?> contexts, String ciState) {
        String fallback = null;
        for (Object ctx : contexts) {
            String url = StatusJson.str(ctx, "detailsUrl");   // CheckRun
            if (url == null) url = StatusJson.str(ctx, "targetUrl"); // StatusContext
            if (url == null) continue;
            if (fallback == null) fallback = url;
            if ("failure".equals(ciState)) {
                String conclusion = StatusJson.str(ctx, "conclusion"); // CheckRun
                String state     = StatusJson.str(ctx, "state");      // StatusContext
                if ("FAILURE".equals(conclusion) || "ERROR".equals(conclusion)
                        || "TIMED_OUT".equals(conclusion)
                        || "FAILURE".equals(state) || "ERROR".equals(state)) {
                    return url;
                }
            }
        }
        return fallback; // first URL for success/pending, or null if none
    }

    private static boolean ignored(StatusConfig.Instance i, String repo) {
        if (repo == null) return false;
        for (String g : i.ignore()) {
            if (repo.matches(g.replace(".", "\\.").replace("*", ".*"))) return true;
        }
        return false;
    }

    // ── GitLab ───────────────────────────────────────────────────────────────

    private static List<ItemEvents> gitlab(StatusConfig.Instance i, Instant from, Instant to, int max)
            throws IOException, InterruptedException {
        GitLabApi api = new GitLabApi(i.url(), i.token(), i.name());
        Object me = api.get("/user");
        String myName = StatusJson.str(me, "username");
        String myId = StatusJson.str(me, "id");
        String sinceIso = from.toString();
        Map<String, ItemEvents.Builder> byKey = new LinkedHashMap<>();
        Map<String, Object> raw = new LinkedHashMap<>();
        // Open MRs
        String[][] lists = {
            { "scope=created_by_me&updated_after=" + sinceIso },
            { "scope=assigned_to_me&updated_after=" + sinceIso },
            { "scope=all&reviewer_id=" + myId + "&updated_after=" + sinceIso }
        };
        for (String[] l : lists) {
            Object mrs = api.get("/merge_requests?state=opened&per_page=" + max + "&" + l[0]);
            for (Object mr : StatusJson.list(mrs)) {
                addGitlab(i, mr, byKey, raw, "open");
            }
        }
        // Merged MRs in window
        Object merged = api.get("/merge_requests?state=merged&scope=created_by_me&per_page=" + max
                + "&updated_after=" + sinceIso);
        for (Object mr : StatusJson.list(merged)) {
            Instant mergedAt = StatusJson.time(StatusJson.at(mr, "merged_at"));
            if (mergedAt != null && inWindow(mergedAt, from, to)) {
                addGitlab(i, mr, byKey, raw, "merged");
            }
        }
        List<ItemEvents.Builder> builders = new ArrayList<>(byKey.values());
        if (builders.size() > max) builders = builders.subList(0, max);
        List<CompletableFuture<Void>> details = new ArrayList<>();
        for (ItemEvents.Builder b : builders) {
            Object mr = raw.get(b.key());
            details.add(CompletableFuture.runAsync(() -> {
                try {
                    gitlabDetails(api, mr, b, myName, from, to);
                } catch (IOException | InterruptedException e) {
                    // details unavailable — item still included without events
                }
            }));
        }
        CompletableFuture.allOf(details.toArray(new CompletableFuture<?>[0])).join();
        return builders.stream().map(ItemEvents.Builder::build).toList();
    }

    private static void addGitlab(StatusConfig.Instance i, Object mr,
            Map<String, ItemEvents.Builder> byKey, Map<String, Object> raw, String state) {
        String ref = StatusJson.str(mr, "references", "full");
        if (ref == null) ref = StatusJson.str(mr, "project_id") + "!" + StatusJson.str(mr, "iid");
        if (ignored(i, ref.replaceFirst("!.*$", ""))) return;
        final String id = ref;
        byKey.computeIfAbsent("gitlab:" + i.name() + ":" + id, k -> {
            ItemEvents.Builder b = new ItemEvents.Builder("gitlab", i.name(), id,
                    StatusJson.str(mr, "title"), StatusJson.str(mr, "web_url"), state,
                    new ArrayList<>());
            raw.put(b.key(), mr);
            return b;
        });
    }

    private static void gitlabDetails(GitLabApi api, Object mr, ItemEvents.Builder b,
            String me, Instant from, Instant to) throws IOException, InterruptedException {
        String base = "/projects/" + StatusJson.str(mr, "project_id")
                + "/merge_requests/" + StatusJson.str(mr, "iid");
        Object full = api.get(base);
        // CI
        String pipeline = StatusJson.str(full, "head_pipeline", "status");
        if (pipeline != null) {
            String ciState = switch (pipeline) {
                case "success" -> "success";
                case "failed", "canceled" -> "failure";
                default -> "pending";
            };
            String pipelineUrl = StatusJson.str(full, "head_pipeline", "web_url");
            b.addEvent(Event.withExtra(Event.CI_UPDATE, "CI", false, from, "CI: " + ciState,
                    pipelineUrl, map2("ci_state", ciState, "ci_url", pipelineUrl)));
        }
        // Approvals
        Object approvals = api.get(base + "/approvals");
        for (Object a : StatusJson.list(approvals, "approved_by")) {
            String who = StatusJson.str(a, "user", "username");
            boolean byMe = me != null && me.equals(who);
            b.addEvent(Event.withExtra(Event.REVIEW, who, byMe, from, "approved",
                    null, map2("review_state", "approved")));
        }
        // Merged_at
        Instant mergedAt = StatusJson.time(StatusJson.at(full, "merged_at"));
        if (mergedAt != null && inWindow(mergedAt, from, to)) {
            String mergedBy = StatusJson.str(full, "merge_user", "username");
            b.addEvent(Event.withExtra(Event.MERGE, mergedBy,
                    me != null && me.equals(mergedBy), mergedAt, "merged", b.url(),
                    map2("merged_by", mergedBy)));
        }
        // Discussions / notes
        Object discussions = api.get(base + "/discussions?per_page=100");
        for (Object d : StatusJson.list(discussions)) {
            for (Object n : StatusJson.list(d, "notes")) {
                if (StatusJson.bool(n, "system")) continue;
                Instant at = StatusJson.time(StatusJson.at(n, "created_at"));
                if (!inWindow(at, from, to)) continue;
                String who = StatusJson.str(n, "author", "username");
                boolean byMe = me != null && me.equals(who);
                boolean resolvable = StatusJson.bool(n, "resolvable");
                String kind = resolvable ? Event.INLINE_COMMENT : Event.COMMENT;
                Map<String, String> extra = new LinkedHashMap<>();
                String path = StatusJson.str(n, "position", "new_path");
                String line = StatusJson.str(n, "position", "new_line");
                if (path != null) extra.put("file", path);
                if (line != null) extra.put("line", line);
                b.addEvent(new Event(kind, who, byMe, at,
                        StatusJson.excerpt(StatusJson.str(n, "body")),
                        StatusJson.str(n, "noteable_url"), extra));
            }
        }
        b.sortEvents();
    }

    // ── Monthly GitHub contributions ─────────────────────────────────────────

    private static final String CONTRIBUTIONS_QUERY = """
            query($from: DateTime!, $to: DateTime!) {
              viewer {
                login
                contributionsCollection(from: $from, to: $to) {
                  commitContributionsByRepository(maxRepositories: 100) {
                    repository { nameWithOwner url }
                    contributions { totalCount }
                  }
                  pullRequestContributions(first: 100) {
                    nodes { pullRequest {
                      number title url state mergedAt createdAt
                      repository { nameWithOwner }
                    } }
                  }
                  pullRequestReviewContributions(first: 100) {
                    nodes {
                      pullRequest { number title url repository { nameWithOwner } }
                      pullRequestReview { submittedAt body state url }
                    }
                  }
                }
              }
            }""";

    record Contributions(
            String login,
            List<RepoCommits> commits,
            List<Object> prs,
            List<Object> reviews,
            String githubUrl) {}

    record RepoCommits(String repo, String repoUrl, int count) {}

    static Contributions fetchContributions(StatusConfig.Instance i, Instant from, Instant to)
            throws IOException, InterruptedException {
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("from", from.toString());
        vars.put("to", to.toString());
        Object data = new GitHubApi(i.url(), i.token(), i.name()).query(CONTRIBUTIONS_QUERY, vars);
        String login = StatusJson.str(data, "viewer", "login");
        Object coll = StatusJson.at(data, "viewer", "contributionsCollection");
        List<RepoCommits> commits = new ArrayList<>();
        for (Object rc : StatusJson.list(coll, "commitContributionsByRepository")) {
            String name = StatusJson.str(rc, "repository", "nameWithOwner");
            String repoUrl = StatusJson.str(rc, "repository", "url");
            int count = StatusJson.integer(StatusJson.at(rc, "contributions", "totalCount"), 0);
            if (count > 0) commits.add(new RepoCommits(name, repoUrl, count));
        }
        List<Object> prs = new ArrayList<>(StatusJson.list(coll, "pullRequestContributions", "nodes"));
        List<Object> reviews = new ArrayList<>(StatusJson.list(coll, "pullRequestReviewContributions", "nodes"));
        return new Contributions(login, commits, prs, reviews, i.url());
    }

    // ── bootstrap: current state of all open items ───────────────────────────

    /**
     * Fetches the current state of ALL open items — no date filter on the query.
     * Events from the last 7 days are collected as context.
     * Used for the first run when no mark exists, or when bootstrap=true is passed.
     */
    static List<ItemEvents> fetchCurrentState(StatusConfig.Instance i, Instant now, int max)
            throws IOException, InterruptedException {
        if (i.token() == null) {
            throw new IOException("no token: set " + i.tokenEnv() + " in the MCP server's environment");
        }
        Instant contextFrom = now.minus(Duration.ofDays(7));
        return switch (i.kind()) {
            case "jira" -> jiraCurrentState(i, contextFrom, now, max);
            case "github" -> githubCurrentState(i, contextFrom, now, max);
            default -> gitlabCurrentState(i, contextFrom, now, max);
        };
    }

    private static List<ItemEvents> jiraCurrentState(StatusConfig.Instance i, Instant from, Instant to, int max)
            throws IOException, InterruptedException {
        JiraApi api = new JiraApi(i.url(), i.token(), i.user(), i.name());
        Object me = api.myself();
        List<String> myIds = new ArrayList<>();
        for (String k : List.of("name", "key", "accountId", "emailAddress")) {
            if (StatusJson.str(me, k) != null) myIds.add(StatusJson.str(me, k));
        }
        // All unresolved assigned issues — no date filter
        String jql = i.jql() != null ? i.jql()
                : "assignee = currentUser() AND resolution = Unresolved ORDER BY priority DESC, updated DESC";
        Object body = api.search(jql, max,
                "summary,status,priority,issuetype,duedate,updated,created,comment", "changelog");
        List<ItemEvents> items = new ArrayList<>();
        for (Object issue : StatusJson.list(body, "issues")) {
            String key = StatusJson.str(issue, "key");
            Object f = StatusJson.at(issue, "fields");
            List<Event> events = new ArrayList<>();
            for (Object history : StatusJson.list(issue, "changelog", "histories")) {
                Instant at = StatusJson.time(StatusJson.at(history, "created"));
                if (!inWindow(at, from, to)) continue;
                Object author = StatusJson.at(history, "author");
                String actor = StatusJson.str(author, "displayName");
                boolean byMe = isMe(myIds, author);
                for (Object item : StatusJson.list(history, "items")) {
                    String field = StatusJson.str(item, "field");
                    String fromVal = StatusJson.str(item, "fromString");
                    String toVal = StatusJson.str(item, "toString");
                    if ("status".equalsIgnoreCase(field)) {
                        events.add(Event.withExtra(Event.STATE_CHANGE, actor, byMe, at,
                                nvl(fromVal) + " → " + nvl(toVal), null,
                                map2("from_state", fromVal, "to_state", toVal)));
                    } else {
                        events.add(Event.withExtra(Event.FIELD_CHANGE, actor, byMe, at,
                                nvl(field) + ": " + nvl(fromVal) + " → " + nvl(toVal), null,
                                map2("field_name", field, "from_value", fromVal, "to_value", toVal)));
                    }
                }
            }
            @SuppressWarnings("unchecked")
            List<Object> allComments = (List<Object>) StatusJson.list(f, "comment", "comments");
            for (Object c : allComments) {
                Instant at = StatusJson.time(StatusJson.at(c, "created"));
                if (!inWindow(at, from, to)) continue;
                Object author = StatusJson.at(c, "author");
                String actor = StatusJson.str(author, "displayName");
                boolean byMe = isMe(myIds, author);
                String commentId = StatusJson.str(c, "id");
                String commentUrl = commentId != null
                        ? i.url() + "/browse/" + key + "?focusedCommentId=" + commentId : null;
                events.add(Event.withUrl(Event.COMMENT, actor, byMe, at,
                        StatusJson.excerpt(StatusJson.str(c, "body")), commentUrl));
            }
            // If no non-me comment fell in the 7-day window, surface the most recent one for context
            boolean hasOthersComment = events.stream()
                    .anyMatch(e -> Event.COMMENT.equals(e.kind()) && !e.byMe());
            if (!hasOthersComment) {
                for (int idx = allComments.size() - 1; idx >= 0; idx--) {
                    Object c = allComments.get(idx);
                    Object author = StatusJson.at(c, "author");
                    if (!isMe(myIds, author)) {
                        Instant at = StatusJson.time(StatusJson.at(c, "created"));
                        String commentId = StatusJson.str(c, "id");
                        String commentUrl = commentId != null
                                ? i.url() + "/browse/" + key + "?focusedCommentId=" + commentId : null;
                        events.add(Event.withUrl(Event.COMMENT, StatusJson.str(author, "displayName"),
                                false, at, StatusJson.excerpt(StatusJson.str(c, "body")), commentUrl));
                        break;
                    }
                }
            }
            // No isEmpty guard — include every open item regardless of recent activity
            events.sort((a, b) -> compareInstants(a.at(), b.at()));
            String state = StatusJson.str(f, "status", "name");
            items.add(new ItemEvents("jira", i.name(), key,
                    StatusJson.str(f, "summary"),
                    i.url() + "/browse/" + key,
                    state != null ? state : "unknown",
                    events));
        }
        return items;
    }

    private static final String GITHUB_BOOTSTRAP_QUERY = """
            query($q1: String!, $q2: String!, $q3: String!, $q4: String!) {
              viewer { login }
              authored: search(query: $q1, type: ISSUE, first: 50) { ...prs }
              review:   search(query: $q2, type: ISSUE, first: 50) { ...prs }
              assigned: search(query: $q3, type: ISSUE, first: 50) { ...prs }
              mentioned:search(query: $q4, type: ISSUE, first: 50) { ...prs }
            }
            fragment prs on SearchResultItemConnection {
              nodes { ... on PullRequest {
                number title url isDraft createdAt updatedAt state
                repository { nameWithOwner }
                author { login }
                reviewDecision mergeable
                commits(last: 1) { nodes { commit { committedDate statusCheckRollup { state
                  contexts(last: 20) { nodes {
                    ... on CheckRun { conclusion detailsUrl }
                    ... on StatusContext { state targetUrl }
                  } }
                } } } }
                reviews(last: 50) { nodes { author { login } state submittedAt body url } }
                reviewThreads(last: 50) { nodes { isResolved
                  comments(last: 1) { nodes { author { login } createdAt body url
                    path startLine } } } }
                comments(last: 30) { nodes { author { login } createdAt body url } }
                reviewRequests(first: 20) { nodes { requestedReviewer { ... on User { login } } } }
              } }
            }""";

    private static List<ItemEvents> githubCurrentState(StatusConfig.Instance i, Instant from, Instant to, int max)
            throws IOException, InterruptedException {
        // All open PRs — no updated: date filter on the searches
        String base = "is:open is:pr archived:false ";
        Map<String, Object> vars = new LinkedHashMap<>();
        vars.put("q1", base + "author:@me");
        vars.put("q2", base + "review-requested:@me");
        vars.put("q3", base + "assignee:@me");
        vars.put("q4", base + "mentions:@me");
        Object data = new GitHubApi(i.url(), i.token(), i.name()).query(GITHUB_BOOTSTRAP_QUERY, vars);
        String me = StatusJson.str(data, "viewer", "login");
        Map<String, ItemEvents.Builder> byUrl = new LinkedHashMap<>();
        for (String alias : List.of("authored", "review", "assigned", "mentioned")) {
            for (Object pr : StatusJson.list(data, alias, "nodes")) {
                String url = StatusJson.str(pr, "url");
                if (url == null || ignored(i, StatusJson.str(pr, "repository", "nameWithOwner"))) continue;
                byUrl.computeIfAbsent(url, u -> githubItemBuilder(i, pr, me, from, to, true));
            }
        }
        List<ItemEvents> result = byUrl.values().stream().map(ItemEvents.Builder::build).toList();
        return result.size() > max ? result.subList(0, max) : result;
    }

    private static List<ItemEvents> gitlabCurrentState(StatusConfig.Instance i, Instant from, Instant to, int max)
            throws IOException, InterruptedException {
        GitLabApi api = new GitLabApi(i.url(), i.token(), i.name());
        Object me = api.get("/user");
        String myName = StatusJson.str(me, "username");
        String myId = StatusJson.str(me, "id");
        Map<String, ItemEvents.Builder> byKey = new LinkedHashMap<>();
        Map<String, Object> raw = new LinkedHashMap<>();
        // All open MRs — no updated_after filter
        String[][] lists = {
            { "scope=created_by_me", "open" },
            { "scope=assigned_to_me", "open" },
            { "scope=all&reviewer_id=" + myId, "open" }
        };
        for (String[] l : lists) {
            Object mrs = api.get("/merge_requests?state=opened&per_page=" + max + "&" + l[0]);
            for (Object mr : StatusJson.list(mrs)) {
                addGitlab(i, mr, byKey, raw, "open");
            }
        }
        List<ItemEvents.Builder> builders = new ArrayList<>(byKey.values());
        if (builders.size() > max) builders = builders.subList(0, max);
        List<CompletableFuture<Void>> details = new ArrayList<>();
        for (ItemEvents.Builder b : builders) {
            Object mr = raw.get(b.key());
            details.add(CompletableFuture.runAsync(() -> {
                try {
                    gitlabDetails(api, mr, b, myName, from, to);
                } catch (IOException | InterruptedException e) { }
            }));
        }
        CompletableFuture.allOf(details.toArray(new CompletableFuture<?>[0])).join();
        return builders.stream().map(ItemEvents.Builder::build).toList();
    }

    // ── helpers ───────────────────────────────────────────────────────────────

    private static boolean inWindow(Instant at, Instant from, Instant to) {
        return at != null && !at.isBefore(from) && !at.isAfter(to);
    }

    private static int compareInstants(Instant a, Instant b) {
        if (a == null) return 1;
        if (b == null) return -1;
        return a.compareTo(b);
    }

    private static String nvl(String s) {
        return s != null ? s : "?";
    }

    private static Map<String, String> map2(String... kv) {
        Map<String, String> m = new LinkedHashMap<>();
        for (int j = 0; j + 1 < kv.length; j += 2) {
            if (kv[j + 1] != null) m.put(kv[j], kv[j + 1]);
        }
        return m;
    }
}
