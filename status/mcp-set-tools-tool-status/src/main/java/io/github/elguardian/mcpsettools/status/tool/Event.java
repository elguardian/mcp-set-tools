package io.github.elguardian.mcpsettools.status.tool;

import java.time.Instant;
import java.util.Map;

/** A single thing that happened on an item within a fetch window. */
record Event(
        String kind,
        String actor,
        boolean byMe,
        Instant at,
        String summary,
        String url,
        Map<String, String> extra) {

    static final String COMMENT = "comment";
    static final String REVIEW = "review";
    static final String REVIEW_REQUEST = "review_request";
    static final String INLINE_COMMENT = "inline_comment";
    static final String THREAD_RESOLVED = "thread_resolved";
    static final String CI_UPDATE = "ci_update";
    static final String PUSH = "push";
    static final String MERGE = "merge";
    static final String CLOSE = "close";
    static final String STATE_CHANGE = "state_change";
    static final String FIELD_CHANGE = "field_change";
    static final String CREATED = "created";

    Event(String kind, String actor, boolean byMe, Instant at, String summary, String url) {
        this(kind, actor, byMe, at, summary, url, Map.of());
    }

    static Event of(String kind, String actor, boolean byMe, Instant at, String summary) {
        return new Event(kind, actor, byMe, at, summary, null, Map.of());
    }

    static Event withUrl(String kind, String actor, boolean byMe, Instant at, String summary, String url) {
        return new Event(kind, actor, byMe, at, summary, url, Map.of());
    }

    static Event withExtra(String kind, String actor, boolean byMe, Instant at, String summary,
            String url, Map<String, String> extra) {
        return new Event(kind, actor, byMe, at, summary, url, extra != null ? extra : Map.of());
    }
}
