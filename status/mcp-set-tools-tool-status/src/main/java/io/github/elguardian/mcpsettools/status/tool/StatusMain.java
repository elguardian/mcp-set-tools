package io.github.elguardian.mcpsettools.status.tool;

import io.github.elguardian.mcpsettools.commons.json.Json;
import io.github.elguardian.mcpsettools.tool.Tool;
import io.github.elguardian.mcpsettools.tool.ToolArgs;
import io.github.elguardian.mcpsettools.tool.ToolException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CLI runner for status tools — no MCP protocol needed.
 *
 * Usage: java -cp mcp-set-tools-mcp.jar
 *            io.github.elguardian.mcpsettools.status.tool.StatusMain
 *            <tool> [key=value ...]
 *
 * Booleans: dry_run=true  Integers: since_days=7  Strings: month=2026-11
 */
public final class StatusMain {

    public static void main(String[] args) throws Exception {
        List<Tool> tools = new StatusTools().tools();
        if (args.length == 0 || "--help".equals(args[0]) || "help".equals(args[0])) {
            System.out.println("Usage: StatusMain <tool> [key=value ...]");
            System.out.println();
            System.out.println("Tools:");
            tools.forEach(t -> System.out.printf("  %-20s %s%n", t.name(), t.title()));
            System.exit(args.length == 0 ? 1 : 0);
        }
        String toolName = args[0];
        Tool found = tools.stream()
                .filter(t -> t.name().equals(toolName))
                .findFirst()
                .orElse(null);
        if (found == null) {
            System.err.println("Unknown tool: " + toolName);
            System.err.println("Available: " + tools.stream().map(Tool::name).toList());
            System.exit(1);
        }
        Map<String, Object> argMap = new LinkedHashMap<>();
        for (int i = 1; i < args.length; i++) {
            String a = args[i];
            int eq = a.indexOf('=');
            if (eq > 0) {
                String key = a.substring(0, eq).replaceFirst("^--", "");
                String val = a.substring(eq + 1);
                if ("true".equalsIgnoreCase(val)) {
                    argMap.put(key, Boolean.TRUE);
                } else if ("false".equalsIgnoreCase(val)) {
                    argMap.put(key, Boolean.FALSE);
                } else {
                    try { argMap.put(key, Integer.parseInt(val)); }
                    catch (NumberFormatException e) { argMap.put(key, val); }
                }
            } else {
                // bare flag treated as true
                argMap.put(a.replaceFirst("^--", ""), Boolean.TRUE);
            }
        }
        try {
            Object result = found.handler().call(new ToolArgs(argMap));
            if (result instanceof String s) {
                System.out.println(s);
            } else {
                System.out.println(Json.write(result));
            }
        } catch (ToolException e) {
            System.err.println("Error: " + e.getMessage());
            System.exit(1);
        }
    }
}
