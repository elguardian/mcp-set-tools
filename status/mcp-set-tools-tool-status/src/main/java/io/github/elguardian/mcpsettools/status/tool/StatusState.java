package io.github.elguardian.mcpsettools.status.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import io.github.elguardian.mcpsettools.commons.json.Json;

/** Stores the mark — the last time the user consumed their status window. */
final class StatusState {

    final Path file;
    Instant mark;

    private StatusState(Path file) {
        this.file = file;
    }

    static Path defaultFile(StatusConfig config) {
        return config.file.resolveSibling("status-state.json");
    }

    static StatusState load(Path file) {
        StatusState s = new StatusState(file);
        try {
            if (Files.isRegularFile(file)) {
                Object root = StatusJson.parse(Files.readString(file));
                // Try new "mark" key first; fall back to old "last_run" key (migration)
                String markStr = StatusJson.str(root, "mark");
                if (markStr == null) {
                    markStr = StatusJson.str(root, "last_run");
                }
                s.mark = StatusJson.time(markStr);
            }
        } catch (IOException e) {
            // broken state file — mark stays null, treated as first run
        }
        return s;
    }

    void save(Instant newMark) throws IOException {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("mark", newMark.toString());
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path tmp = Files.createTempFile(file.toAbsolutePath().getParent(), ".status", ".tmp");
        Files.writeString(tmp, Json.write(root));
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
