package io.github.elguardian.mcpsettools.tool;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Runtime-settable overrides for environment-variable secrets. Checked before the process
 * environment so tokens and credentials can be refreshed without restarting the server.
 *
 * <p>Resolution order on every {@link #get} call:
 * <ol>
 *   <li>Manual override (set via {@link #set})
 *   <li>Secrets file ({@code ~/.mcp-set-tools/secrets.env} or {@code $MCPSETTOOLS_HOME/secrets.env}),
 *       re-read automatically when its modification time changes — edit the file and the next
 *       tool call picks up the new value with no restart.
 *   <li>Environment variable
 *   <li>System property
 * </ol>
 *
 * <p>The secrets file uses {@code KEY=VALUE} lines; blank lines and {@code #} comments are ignored.
 */
public final class Secrets {

    private static final ConcurrentHashMap<String, String> overrides = new ConcurrentHashMap<>();
    private static volatile Map<String, String> fileSecrets = Map.of();
    private static volatile long fileLastModified = Long.MIN_VALUE;
    private static final Object RELOAD_LOCK = new Object();

    private Secrets() {
    }

    /**
     * Sets a runtime override for the named variable. A null or blank value clears the override
     * instead, restoring the secrets file or process environment as the source.
     */
    public static void set(String name, String value) {
        if (value == null || value.isBlank()) {
            overrides.remove(name);
        } else {
            overrides.put(name, value.strip());
        }
    }

    /** Removes the manual override for {@code name}; the secrets file or env var takes effect. */
    public static void clear(String name) {
        overrides.remove(name);
    }

    /** Names of variables that currently have a manual runtime override. */
    public static Set<String> overriddenNames() {
        return Collections.unmodifiableSet(overrides.keySet());
    }

    /**
     * The value for {@code name} from the first source that has it: manual override, secrets
     * file (auto-reloaded on change), environment variable, system property; null when absent
     * or blank in all sources.
     */
    public static String get(String name) {
        if (name == null) {
            return null;
        }
        String v = overrides.get(name);
        if (v != null) {
            return v;
        }
        reloadFileIfChanged();
        v = fileSecrets.get(name);
        if (v != null) {
            return v;
        }
        v = System.getenv(name);
        if (v == null || v.isBlank()) {
            v = System.getProperty(name);
        }
        return v == null || v.isBlank() ? null : v.strip();
    }

    /** The default secrets file: {@code $MCPSETTOOLS_HOME/secrets.env} or {@code ~/.mcp-set-tools/secrets.env}. */
    static Path defaultSecretsFile() {
        String h = System.getenv("MCPSETTOOLS_HOME");
        if (h == null || h.isBlank()) {
            h = System.getProperty("MCPSETTOOLS_HOME");
        }
        Path home = h != null && !h.isBlank()
                ? Path.of(h.strip())
                : Path.of(System.getProperty("user.home"), ".mcp-set-tools");
        return home.resolve("secrets.env");
    }

    private static void reloadFileIfChanged() {
        Path file = defaultSecretsFile();
        synchronized (RELOAD_LOCK) {
            long mtime;
            try {
                mtime = Files.getLastModifiedTime(file).toMillis();
            } catch (IOException e) {
                if (fileLastModified != Long.MIN_VALUE) {
                    fileSecrets = Map.of();
                    fileLastModified = Long.MIN_VALUE;
                }
                return;
            }
            if (mtime == fileLastModified) {
                return;
            }
            try {
                Map<String, String> loaded = new LinkedHashMap<>();
                for (String line : Files.readAllLines(file)) {
                    String trimmed = line.strip();
                    if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                        continue;
                    }
                    int eq = trimmed.indexOf('=');
                    if (eq > 0) {
                        String key = trimmed.substring(0, eq).strip();
                        String val = trimmed.substring(eq + 1).strip();
                        if (!key.isEmpty() && !val.isEmpty()) {
                            loaded.put(key, val);
                        }
                    }
                }
                fileSecrets = Map.copyOf(loaded);
                fileLastModified = mtime;
            } catch (IOException e) {
                // keep the previous values
            }
        }
    }
}
