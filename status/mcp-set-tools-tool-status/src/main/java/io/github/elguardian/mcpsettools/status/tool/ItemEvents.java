package io.github.elguardian.mcpsettools.status.tool;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** An item (Jira issue, PR, MR) with all events on it in the fetch window. */
record ItemEvents(
        String source,
        String instance,
        String id,
        String title,
        String url,
        String state,
        List<Event> events) {

    private static final Set<String> CLOSED_STATES =
            Set.of("merged", "closed", "resolved", "done", "fixed", "won't fix", "duplicate");

    boolean closed() {
        return state != null && CLOSED_STATES.contains(state.toLowerCase());
    }

    boolean hasOthersActivity() {
        return events.stream().anyMatch(e -> !e.byMe());
    }

    static final class Builder {
        final String source, instance, id, title, url;
        String state;
        final List<Event> events;

        Builder(String source, String instance, String id,
                String title, String url, String state, List<Event> events) {
            this.source = source;
            this.instance = instance;
            this.id = id;
            this.title = title;
            this.url = url;
            this.state = state;
            this.events = events != null ? events : new ArrayList<>();
        }

        String key() { return source + ":" + instance + ":" + id; }
        String url() { return url; }
        void addEvent(Event e) { if (e != null) events.add(e); }

        void sortEvents() {
            events.sort((a, b) -> {
                if (a.at() == null) return 1;
                if (b.at() == null) return -1;
                return a.at().compareTo(b.at());
            });
        }

        ItemEvents build() {
            return new ItemEvents(source, instance, id, title, url, state, List.copyOf(events));
        }
    }
}
