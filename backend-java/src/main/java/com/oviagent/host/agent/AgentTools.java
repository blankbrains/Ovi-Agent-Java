package com.oviagent.host.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 与 Python {@code ovi_agent.agent} 的 TOOLS / 计划模式白名单 / 核心工具集对齐。 */
public final class AgentTools {

    public static final Set<String> PLAN_ALLOWED_TOOLS = Set.of(
            "read_file", "list_files", "web_search", "get_current_time", "history_search", "history_read",
            "session_search", "memory_list", "memory_read", "wiki_search", "wiki_read",
            "task_create", "task_update", "task_get", "task_list", "evidence_search", "evidence_read", "tool_catalog"
    );

    public static final Set<String> CORE_TOOLS = Set.of(
            "read_file", "list_files", "write_file", "shell", "web_search", "get_current_time",
            "task_create", "task_update", "task_get", "task_list", "tool_catalog"
    );

    /** Benchmark tasks must inspect the checked-out repository, not search for public solutions. */
    public static final Set<String> BENCHMARK_TOOLS = Set.of("read_file", "list_files", "write_file", "shell");

    public static final List<Map<String, Object>> TOOLS = buildTools();

    private AgentTools() {}

    private static Map<String, Object> prop(String type) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("type", type);
        return p;
    }

    private static Map<String, Object> prop(String type, String description) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("type", type);
        p.put("description", description);
        return p;
    }

    private static Map<String, Object> arrayProp(String itemType) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("type", "array");
        Map<String, Object> items = new LinkedHashMap<>();
        items.put("type", itemType);
        p.put("items", items);
        return p;
    }

    public static Map<String, Object> definition(String name, String description,
                                                 Map<String, Object> properties, List<String> required) {
        Map<String, Object> fn = new LinkedHashMap<>();
        fn.put("name", name);
        fn.put("description", description);
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("type", "object");
        params.put("properties", properties);
        params.put("required", required == null ? new ArrayList<>() : required);
        fn.put("parameters", params);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", "function");
        out.put("function", fn);
        return out;
    }

    private static Map<String, Object> props(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            out.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return out;
    }

    private static List<Map<String, Object>> buildTools() {
        List<Map<String, Object>> tools = new ArrayList<>();
        tools.add(definition("read_file", "Read a UTF-8 text file inside the workspace.",
                props("path", prop("string")), List.of("path")));
        tools.add(definition("write_file", "Write a UTF-8 text file inside the workspace.",
                props("path", prop("string"), "content", prop("string")), List.of("path", "content")));
        tools.add(definition("list_files", "List files in a workspace directory.",
                props("path", prop("string")), List.of()));
        tools.add(definition("shell", "Run a command in the workspace after human approval.",
                props("command", prop("string")), List.of("command")));
        tools.add(definition("publish_file", "Publish an existing workspace file as a deliverable.",
                props("path", prop("string"), "title", prop("string"), "description", prop("string")),
                List.of("path", "title")));
        tools.add(definition("remember", "Store stable user information or reusable knowledge in long-term memory.",
                props("title", prop("string"), "summary", prop("string"), "content", prop("string")),
                List.of("title", "summary", "content")));

        tools.add(definition("artifact_publish", "Publish exactly one workspace file or public http(s) URL as a deliverable.",
                props("path", prop("string"), "url", prop("string"), "title", prop("string"), "description", prop("string")),
                List.of("title")));
        tools.add(definition("get_current_time", "Return the current time in an IANA timezone.",
                props("timezone", prop("string")), List.of()));
        tools.add(definition("web_search", "Search the web and return titles, URLs and snippets.",
                props("query", prop("string"), "limit", prop("integer")), List.of("query")));
        tools.add(definition("http_request", "Perform an HTTP request to a public URL.",
                props("url", prop("string"), "method", prop("string"), "headers", prop("object"), "body", prop("string")),
                List.of("url")));
        tools.add(definition("history_search", "Search prior messages in this conversation.",
                props("query", prop("string"), "limit", prop("integer")), List.of("query")));
        tools.add(definition("history_read", "Read a range of prior conversation messages.",
                props("offset", prop("integer"), "limit", prop("integer")), List.of()));
        tools.add(definition("session_search", "Search messages across past conversations on this device.",
                props("query", prop("string"), "limit", prop("integer")), List.of("query")));
        tools.add(definition("memory_list", "List the long-term memory index.",
                props("status", prop("string")), List.of()));
        tools.add(definition("memory_read", "Read one long-term memory record.",
                props("memory_id", prop("string")), List.of("memory_id")));
        tools.add(definition("memory_create", "Propose a durable long-term memory for human review.",
                props("title", prop("string"), "summary", prop("string"), "content", prop("string")),
                List.of("title", "summary", "content")));
        tools.add(definition("memory_update", "Update a long-term memory.",
                props("memory_id", prop("string"), "title", prop("string"), "summary", prop("string"), "content", prop("string")),
                List.of("memory_id")));
        tools.add(definition("memory_archive", "Archive a long-term memory.",
                props("memory_id", prop("string"), "reason", prop("string")), List.of("memory_id")));
        tools.add(definition("core_memory_update", "Set one stable core-memory entry.",
                props("key", prop("string"), "value", prop("string")), List.of("key", "value")));
        tools.add(definition("core_memory_remove", "Remove one core-memory entry.",
                props("key", prop("string")), List.of("key")));
        tools.add(definition("task_create", "Create a tracked task with structured steps.",
                props("title", prop("string"), "goal", prop("string"), "description", prop("string"),
                        "steps", arrayProp("object"), "constraints", arrayProp("string"),
                        "success_criteria", arrayProp("string")),
                List.of("title", "goal")));
        tools.add(definition("task_update", "Update task state, facts or steps.",
                props("task_id", prop("string"), "status", prop("string"), "description", prop("string"),
                        "constraints", arrayProp("string"), "success_criteria", arrayProp("string"),
                        "state", arrayProp("string"), "key_facts", arrayProp("string"), "steps", arrayProp("object")),
                List.of("task_id")));
        tools.add(definition("task_get", "Read a tracked task.",
                props("task_id", prop("string")), List.of("task_id")));
        tools.add(definition("task_list", "List tracked tasks.",
                props("status", prop("string"), "limit", prop("integer")), List.of()));
        tools.add(definition("wiki_search", "Search reviewed project Wiki entries.",
                props("query", prop("string"), "limit", prop("integer")), List.of("query")));
        tools.add(definition("wiki_read", "Read one reviewed project Wiki entry.",
                props("entry_id", prop("string")), List.of("entry_id")));
        tools.add(definition("wiki_propose", "Propose a project fact or reusable experience for human review.",
                props("title", prop("string"), "summary", prop("string"), "content", prop("string"),
                        "source_type", prop("string"), "source_ref", prop("string"),
                        "applicability", prop("string"), "supersedes_id", prop("string")),
                List.of("title", "summary", "content", "source_type", "source_ref", "applicability")));
        tools.add(definition("skill_read", "Read the instructions for an available skill.",
                props("name", prop("string"), "scope", prop("string")), List.of("name")));
        tools.add(definition("skill_resource_read", "Read a resource inside an installed skill.",
                props("name", prop("string"), "path", prop("string"), "scope", prop("string")), List.of("name", "path")));
        tools.add(definition("evidence_search", "Search durable run evidence.",
                props("query", prop("string"), "run_id", prop("string"), "kind", prop("string"), "limit", prop("integer")),
                List.of("query")));
        tools.add(definition("evidence_read", "Read one evidence record.",
                props("evidence_id", prop("string")), List.of("evidence_id")));
        tools.add(definition("automation_create", "Create a once, interval or cron automation.",
                props("title", prop("string"), "prompt", prop("string"), "kind", prop("string"),
                        "run_at", prop("string"), "interval_seconds", prop("integer"),
                        "cron_expr", prop("string"), "timezone", prop("string")),
                List.of("title", "prompt", "kind")));
        tools.add(definition("automation_list", "List automations.", props(), List.of()));
        tools.add(definition("automation_get", "Read an automation.",
                props("automation_id", prop("string")), List.of("automation_id")));
        tools.add(definition("automation_pause", "Pause an automation.",
                props("automation_id", prop("string")), List.of("automation_id")));
        tools.add(definition("automation_resume", "Resume an automation.",
                props("automation_id", prop("string")), List.of("automation_id")));
        tools.add(definition("automation_cancel", "Cancel an automation.",
                props("automation_id", prop("string")), List.of("automation_id")));
        tools.add(definition("tool_catalog", "Find and activate additional tools for this run by capability or name.",
                props("query", prop("string", "Capability to find, for example memory, session search, HTTP, evidence, automation, MCP.")),
                List.of("query")));
        return tools;
    }

    public static List<Map<String, Object>> builtinToolDefinitions(String mode) {
        if (!"plan".equals(mode)) return TOOLS;
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> item : TOOLS) {
            if (PLAN_ALLOWED_TOOLS.contains(functionName(item))) out.add(item);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    public static String functionName(Map<String, Object> definition) {
        Object fn = definition.get("function");
        if (fn instanceof Map<?, ?> m) return String.valueOf(m.get("name"));
        return "";
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> function(Map<String, Object> definition) {
        return (Map<String, Object>) definition.get("function");
    }
}
