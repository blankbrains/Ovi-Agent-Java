package com.oviagent.host;

import com.oviagent.host.agent.ModelClient;
import com.oviagent.host.agent.ModelInvoker;
import com.oviagent.host.agent.ToolExecutor;
import com.oviagent.host.application.Application;
import com.oviagent.host.server.Hub;
import com.oviagent.host.server.RpcFault;
import com.oviagent.host.util.Json;
import com.oviagent.host.util.Util;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ApplicationTest {

    @TempDir
    Path tmp;
    Application app;

    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) out.put(String.valueOf(kv[i]), kv[i + 1]);
        return out;
    }

    private static Map<String, Boolean> allChecks() {
        Map<String, Boolean> c = new LinkedHashMap<>();
        for (String k : List.of("relevance", "source", "applicability", "sensitive_information", "prompt_injection")) c.put(k, true);
        return c;
    }

    private Application newApp() {
        OviAgentProperties settings = new OviAgentProperties();
        settings.setDataDir(tmp.resolve("data"));
        settings.setWorkspaceDir(tmp.resolve("workspace"));
        settings.setUserSkillsDir(tmp.resolve("user-skills"));
        settings.setApiKey("");
        settings.setProvider("openai");
        settings.setBaseUrl("https://api.openai.com/v1");
        Application application = new Application(settings, new Hub());
        application.start();
        return application;
    }

    @BeforeEach
    void setUp() {
        app = newApp();
    }

    @AfterEach
    void tearDown() {
        if (app != null) app.close();
    }

    private Object rpc(String method, Map<String, Object> params) {
        return app.call(method, params);
    }

    private Map<String, Object> rpcMap(String method, Map<String, Object> params) {
        return Json.toMap(rpc(method, params));
    }

    @Test
    void rpcContractContainsExpectedMethods() {
        assertTrue(app.implementedMethods().containsAll(Application.RPC_METHODS));
        assertEquals(70, Application.RPC_METHODS.size());
        Map<String, Object> info = rpcMap("system.info", new LinkedHashMap<>());
        assertEquals("Ovi-Agent", info.get("name"));
        assertTrue(((List<?>) info.get("rpc_methods")).containsAll(Application.RPC_METHODS));
    }

    @Test
    void conversationAndOfflineRun() {
        Map<String, Object> conversation = Json.toMap(rpcMap("conversation.create", new LinkedHashMap<>()).get("conversation"));
        Map<String, Object> response = rpcMap("conversation.send",
                m("conversation_id", conversation.get("id"), "content", "你好", "mode", "normal"));
        Map<String, Object> run = Json.toMap(response.get("run"));
        assertEquals("completed", run.get("status"));
        assertTrue(String.valueOf(response.get("content")).contains("模型尚未配置"));
        Map<String, Object> detail = rpcMap("conversation.get", m("conversation_id", conversation.get("id")));
        List<String> roles = new ArrayList<>();
        for (Object msg : (List<?>) detail.get("messages")) roles.add(String.valueOf(Json.toMap(msg).get("role")));
        assertEquals(List.of("user", "assistant"), roles);
    }

    @Test
    void firstMessageSetsConversationTitleOnce() {
        Map<String, Object> conversation = Json.toMap(rpcMap("conversation.create", new LinkedHashMap<>()).get("conversation"));
        String cid = String.valueOf(conversation.get("id"));
        assertEquals("新对话", conversation.get("title"));
        rpcMap("conversation.send", m("conversation_id", cid,
                "content", "  \n  帮我整理这个项目的运行方法和配置步骤  \n其他说明", "mode", "normal"));
        Map<String, Object> detail = rpcMap("conversation.get", m("conversation_id", cid));
        String title = String.valueOf(Json.toMap(detail.get("conversation")).get("title"));
        assertEquals("帮我整理这个项目的运行方法和配置步骤", title);
        rpcMap("conversation.send", m("conversation_id", cid, "content", "再补充测试命令", "mode", "normal"));
        assertEquals(title, Json.toMap(rpcMap("conversation.get", m("conversation_id", cid)).get("conversation")).get("title"));
        Map<String, Object> custom = Json.toMap(rpcMap("conversation.create", m("title", "我起的标题")).get("conversation"));
        rpcMap("conversation.send", m("conversation_id", custom.get("id"), "content", "不要覆盖标题", "mode", "normal"));
        assertEquals("我起的标题", Json.toMap(rpcMap("conversation.get", m("conversation_id", custom.get("id"))).get("conversation")).get("title"));
    }

    @Test
    void sessionSearchFindsOtherConversationsAndTracksDeletion() throws Exception {
        String first = String.valueOf(Json.toMap(rpcMap("conversation.create", m("title", "First")).get("conversation")).get("id"));
        String second = String.valueOf(Json.toMap(rpcMap("conversation.create", m("title", "Second")).get("conversation")).get("id"));
        // 通过 conversation.send 写入消息（离线模型返回固定文本，不影响用户消息入库）
        rpcMap("conversation.send", m("conversation_id", first, "content", "青色星球的季度报告", "mode", "normal"));
        rpcMap("conversation.send", m("conversation_id", second, "content", "无关的消息", "mode", "normal"));
        Map<String, Object> result = rpcMap("conversation.search", m("query", "星球"));
        List<?> matches = (List<?>) result.get("matches");
        assertEquals(1, matches.size());
        Map<String, Object> match = Json.toMap(matches.get(0));
        assertEquals(first, match.get("conversation_id"));
        assertEquals("First", match.get("title"));
        assertEquals(1, ((List<?>) rpcMap("conversation.search", m("query", "青色星球")).get("matches")).size());
        rpcMap("conversation.delete", m("conversation_id", first));
        assertTrue(((List<?>) rpcMap("conversation.search", m("query", "星球")).get("matches")).isEmpty());
    }

    @Test
    void conversationDeleteDetachesRunsAndRelatedState() throws Exception {
        Map<String, Object> conversation = Json.toMap(rpcMap("conversation.create", m("title", "Detach")).get("conversation"));
        String cid = String.valueOf(conversation.get("id"));
        rpcMap("conversation.send", m("conversation_id", cid, "content", "hello", "mode", "normal"));
        // 插入一条带检查点的 Run 和一条会话级权限规则，验证删除后断开引用且保留审计数据。
        String rid = "run-detach";
        String stamp = Util.now();
        app.db().execute("INSERT INTO runs VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                rid, cid, "completed", "hello", stamp, stamp, stamp, stamp, null, "completed", null, null, null, null, null, "normal");
        app.db().execute("INSERT INTO checkpoints VALUES(?,?,?,?,?,?)", rid, cid, 1, Json.dumps(m("next_step", 2)), stamp, stamp);
        app.db().execute("INSERT INTO permission_rules(id,tool_name,effect,scope,scope_id,matcher_json,description,created_at) VALUES(?,?,?,?,?,?,?,?)",
                "rule-1", "shell", "allow", "conversation", cid, "{}", "test", stamp);
        Map<String, Object> autom = Json.toMap(rpcMap("automation.create", m("title", "Auto", "prompt", "p", "kind", "interval",
                "interval_seconds", 3600, "timezone", "UTC", "conversation_id", cid)).get("automation"));
        rpcMap("conversation.delete", m("conversation_id", cid));
        assertThrows(RpcFault.class, () -> rpc("conversation.get", m("conversation_id", cid)));
        Map<String, Object> detached = Json.toMap(rpcMap("run.get", m("run_id", rid)).get("run"));
        assertNull(detached.get("conversation_id"));
        assertNull(Json.toMap(rpcMap("automation.get", m("automation_id", autom.get("id"))).get("automation")).get("conversation_id"));
        assertEquals(0, ((List<?>) app.db().fetchAll("SELECT 1 FROM permission_rules WHERE scope='conversation' AND scope_id=?", cid)).size());
        assertNotNull(app.db().fetchOne("SELECT 1 FROM checkpoints WHERE run_id=?", rid));
        RpcFault recoverError = assertThrows(RpcFault.class, () -> rpc("run.recover", m("run_id", rid)));
        assertEquals(-32001, recoverError.code());
        Map<String, Object> trace = rpcMap("trace.get", m("run_id", rid));
        assertNull(Json.toMap(trace.get("trace")).get("conversation_id"));
    }

    @Test
    void traceReportsEachModelCallOnceAndKeepsAuxiliaryUsage() throws Exception {
        String cid = String.valueOf(Json.toMap(rpcMap("conversation.create", new LinkedHashMap<>()).get("conversation")).get("id"));
        String rid = "run-trace";
        String stamp = Util.now();
        app.db().execute("INSERT INTO runs VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                rid, cid, "completed", "Inspect usage", stamp, stamp, stamp, stamp, null, "completed", null, null, null, null, null, "normal");
        insertEvent(rid, 1, "assistant_message", m("step", 1, "message", m("role", "assistant", "content", "one"),
                "usage", m("input_tokens", 100, "output_tokens", 20, "total_tokens", 120,
                        "cached_input_tokens", 60, "uncached_input_tokens", 40, "cache_read_input_tokens", 60)));
        insertEvent(rid, 2, "assistant_message", m("step", 2, "message", m("role", "assistant", "content", "two"),
                "usage", m("input_tokens", 80, "output_tokens", 10, "total_tokens", 90)));
        insertEvent(rid, 3, "agent_completed", m("usage", m("input_tokens", 180, "output_tokens", 30, "total_tokens", 210)));
        insertEvent(rid, 4, "auxiliary_model_completed", m("role", "memory_reflection",
                "usage", m("input_tokens", 30, "output_tokens", 5, "total_tokens", 35)));
        Map<String, Object> report = rpcMap("trace.get", m("run_id", rid));
        Map<String, Object> trace = Json.toMap(report.get("trace"));
        Map<String, Object> usageSummary = Json.toMap(report.get("usage_summary"));
        assertEquals(210, ((Number) trace.get("total_tokens")).intValue());
        assertEquals(2, ((Number) Json.toMap(usageSummary.get("main_agent")).get("model_calls")).intValue());
        assertNull(Json.toMap(usageSummary.get("main_agent")).get("cached_input_tokens"));
        assertEquals(35, ((Number) Json.toMap(usageSummary.get("memory_reflection")).get("total_tokens")).intValue());
        assertEquals(245, ((Number) Json.toMap(usageSummary.get("provider_total")).get("total_tokens")).intValue());
    }

    @Test
    void recoveredRunBudgetIncludesInheritedUsageWithoutDoubleCounting() throws Exception {
        String cid = String.valueOf(Json.toMap(rpcMap("conversation.create", new LinkedHashMap<>()).get("conversation")).get("id"));
        String rid = "run-recovered";
        String stamp = Util.now();
        app.db().execute("INSERT INTO runs VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                rid, cid, "completed", "Resume", stamp, stamp, stamp, stamp, null, "completed", null, null, null, null, null, "normal");
        insertEvent(rid, 1, "run_recovered", m("step", 3, "inherited_usage", m("input_tokens", 500, "output_tokens", 100, "total_tokens", 600),
                "inherited_model_calls", 2));
        insertEvent(rid, 2, "assistant_message", m("step", 3, "usage", m("input_tokens", 50, "output_tokens", 20, "total_tokens", 70)));
        Map<String, Object> report = rpcMap("trace.get", m("run_id", rid));
        Map<String, Object> usageSummary = Json.toMap(report.get("usage_summary"));
        assertEquals(70, ((Number) Json.toMap(usageSummary.get("main_agent")).get("total_tokens")).intValue());
        Map<String, Object> budget = Json.toMap(usageSummary.get("budget"));
        assertEquals(670, ((Number) budget.get("run_budget_chargeable_tokens")).intValue());
        assertEquals(3, ((Number) budget.get("run_budget_model_calls")).intValue());
    }

    private void insertEvent(String rid, int sequence, String type, Map<String, Object> payload) throws Exception {
        String stamp = Util.now();
        Map<String, Object> event = new LinkedHashMap<>(payload);
        event.put("type", type);
        event.put("run_id", rid);
        event.put("sequence", sequence);
        app.db().execute("INSERT INTO events VALUES(?,?,?,?,?,?)", rid + "-" + sequence, rid, sequence, type, stamp, Json.dumps(event));
    }

    @Test
    void artifactListFiltersRunBeforeLimit() throws Exception {
        Map<String, Object> target = m("id", "target", "run_id", "older-run", "conversation_id", "conversation", "title", "Wanted");
        app.db().execute("INSERT INTO artifacts VALUES(?,?,?)", target.get("id"), Json.dumps(target), "2020-01-01T00:00:00Z");
        for (int i = 0; i < 3; i++) {
            Map<String, Object> item = m("id", "other-" + i, "run_id", "newer-run", "title", "Other");
            app.db().execute("INSERT INTO artifacts VALUES(?,?,?)", item.get("id"), Json.dumps(item), Util.now());
        }
        Map<String, Object> result = rpcMap("artifact.list", m("run_id", "older-run", "limit", 1));
        List<?> artifacts = (List<?>) result.get("artifacts");
        assertEquals(1, artifacts.size());
        assertEquals("target", Json.toMap(artifacts.get(0)).get("id"));
    }

    @Test
    void automationLifecycle() {
        Map<String, Object> item = Json.toMap(rpcMap("automation.create",
                m("title", "Daily", "prompt", "Summarize", "kind", "interval", "interval_seconds", 3600)).get("automation"));
        assertEquals("active", item.get("status"));
        assertEquals("paused", Json.toMap(rpcMap("automation.pause", m("automation_id", item.get("id"))).get("automation")).get("status"));
        assertEquals("active", Json.toMap(rpcMap("automation.resume", m("automation_id", item.get("id"))).get("automation")).get("status"));
        assertEquals("cancelled", Json.toMap(rpcMap("automation.cancel", m("automation_id", item.get("id"))).get("automation")).get("status"));
    }

    @Test
    void approvalIsSingleUse() throws Exception {
        String cid = String.valueOf(Json.toMap(rpcMap("conversation.create", new LinkedHashMap<>()).get("conversation")).get("id"));
        String rid = "run-approval";
        String stamp = Util.now();
        app.db().execute("INSERT INTO runs VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                rid, cid, "running", "Approval", stamp, stamp, stamp, null, null, null, null, null, null, null, null, "normal");
        java.util.concurrent.CompletableFuture<Boolean> waiter = java.util.concurrent.CompletableFuture.supplyAsync(
                () -> app.requestApprovalForTest(rid, "call-1", m("command", "echo hi"), "test"));
        List<?> approvals = List.of();
        for (int i = 0; i < 100; i++) {
            approvals = (List<?>) rpcMap("approval.list", m("status", "pending")).get("approvals");
            if (!approvals.isEmpty()) break;
            Thread.sleep(20);
        }
        Map<String, Object> approval = Json.toMap(approvals.get(0));
        rpcMap("approval.approve", m("approval_id", approval.get("id")));
        assertTrue(waiter.get(5, java.util.concurrent.TimeUnit.SECONDS));
        RpcFault error = assertThrows(RpcFault.class, () -> rpc("approval.deny", m("approval_id", approval.get("id"))));
        assertEquals(-32001, error.code());
    }

    @Test
    void skillAndMcpManagement() {
        Map<String, Object> skill = Json.toMap(rpcMap("skill.install",
                m("name", "writer", "description", "Writes", "instructions", "Write clearly", "scope", "project")).get("skill"));
        assertEquals(true, skill.get("enabled"));
        Map<String, Object> disabled = Json.toMap(rpcMap("skill.set_enabled",
                m("name", "writer", "scope", "project", "enabled", false)).get("skill"));
        assertEquals(false, disabled.get("enabled"));
        Map<String, Object> mcp = rpcMap("mcp.add", m("name", "files", "command", "node", "args", List.of("server.js"), "env", Map.of(), "enabled", true));
        assertEquals(true, mcp.get("restart_required"));
        Map<String, Object> overview = rpcMap("extension.list", new LinkedHashMap<>());
        boolean foundWriter = false;
        for (Object s : (List<?>) overview.get("skills")) if ("writer".equals(Json.toMap(s).get("name"))) foundWriter = true;
        assertTrue(foundWriter);
        assertEquals("files", Json.toMap(((List<?>) Json.toMap(overview.get("mcp")).get("servers")).get(0)).get("name"));
    }

    @Test
    void skillScopesAreIsolatedAndProjectNameWins() {
        rpcMap("skill.install", m("name", "report", "scope", "user", "description", "User", "instructions", "User instructions"));
        Map<String, Object> project = Json.toMap(rpcMap("skill.install",
                m("name", "report", "scope", "project", "description", "Project", "instructions", "Project instructions")).get("skill"));
        assertTrue(String.valueOf(project.get("location")).startsWith(app.settings().getDataDir().toString()));
        String catalog = app.skillCatalogForTest();
        assertTrue(catalog.contains("report (project): Project"));
        assertFalse(catalog.contains("report (user)"));
        String cid = String.valueOf(Json.toMap(rpcMap("conversation.create", new LinkedHashMap<>()).get("conversation")).get("id"));
        String rid = "run-skill-read";
        String stamp = Util.now();
        try {
            app.db().execute("INSERT INTO runs VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    rid, cid, "running", "Read", stamp, stamp, stamp, null, null, null, null, null, null, null, null, "normal");
        } catch (Exception e) {
            fail(e);
        }
        Map<String, Object> result = Json.toMap(app.toolCall("skill_read", m("name", "report"), rid, "normal"));
        assertTrue(String.valueOf(result.get("content")).contains("Project instructions"));
    }

    @Test
    void reviewedWikiAndMemoryAreTheOnlyNewContextEntries() {
        Map<String, Object> wiki = Json.toMap(rpcMap("wiki.propose", m("title", "API convention", "summary", "Use JSON-RPC",
                "content", "Host operations use JSON-RPC.", "source_type", "manual", "source_ref", "maintainer note",
                "applicability", "Host API")).get("entry"));
        Map<String, Object> memory = Json.toMap(rpcMap("memory.propose", m("title", "Language", "summary", "Chinese replies",
                "content", "Reply in Chinese.", "source_ref", "user preference", "applicability", "user")).get("memory"));
        assertEquals(0, ((List<?>) rpcMap("wiki.list", m("status", "active")).get("entries")).size());
        assertEquals(0, rpcMap("memory.list", new LinkedHashMap<>()).get("active_count"));
        rpcMap("wiki.approve", m("entry_id", wiki.get("id"), "checks", allChecks()));
        rpcMap("memory.approve", m("memory_id", memory.get("id"), "checks", allChecks()));
        assertTrue(((List<?>) rpcMap("wiki.list", m("status", "active")).get("entries")).size() == 1);
        Map<String, Object> memoryList = rpcMap("memory.list", new LinkedHashMap<>());
        assertEquals(1, memoryList.get("active_count"));
        rpcMap("wiki.quarantine", m("entry_id", wiki.get("id"), "reason", "Outdated"));
        rpcMap("memory.quarantine", m("memory_id", memory.get("id"), "reason", "Wrong preference"));
        assertEquals(0, ((List<?>) rpcMap("wiki.list", m("status", "active")).get("entries")).size());
        assertEquals(0, rpcMap("memory.list", new LinkedHashMap<>()).get("active_count"));
    }

    @Test
    void skillVersionsCanRestore() {
        Map<String, Object> first = Json.toMap(rpcMap("skill.install",
                m("name", "writer", "scope", "project", "description", "Write", "instructions", "Draft then verify the output.")).get("skill"));
        Map<String, Object> second = Json.toMap(rpcMap("skill.install",
                m("name", "writer", "scope", "project", "description", "Write", "instructions", "Draft, revise, then verify.")).get("skill"));
        assertEquals(1, first.get("version"));
        assertEquals(2, second.get("version"));
        List<Integer> versions = new ArrayList<>();
        for (Object v : (List<?>) rpcMap("skill.history", m("name", "writer", "scope", "project")).get("versions")) {
            versions.add(((Number) Json.toMap(v).get("version")).intValue());
        }
        assertEquals(List.of(2, 1), versions);
        Map<String, Object> restored = Json.toMap(rpcMap("skill.restore", m("name", "writer", "scope", "project", "version", 1)).get("skill"));
        assertEquals(3, restored.get("version"));
        String cid = String.valueOf(Json.toMap(rpcMap("conversation.create", new LinkedHashMap<>()).get("conversation")).get("id"));
        String rid = "run-restore";
        try {
            app.db().execute("INSERT INTO runs VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    rid, cid, "running", "Read skill", Util.now(), Util.now(), Util.now(), null, null, null, null, null, null, null, null, "normal");
        } catch (Exception e) {
            fail(e);
        }
        Map<String, Object> read = Json.toMap(app.toolCall("skill_read", m("name", "writer"), rid, "normal"));
        assertTrue(String.valueOf(read.get("content")).contains("Draft then verify"));
    }

    @Test
    void quarantiningPromotedSkillDisablesIt() {
        Map<String, Object> item = Json.toMap(rpcMap("skill.install",
                m("name", "writer", "scope", "project", "description", "Write", "instructions", "Draft and verify.")).get("skill"));
        Map<String, Object> candidate = m("id", "candidate-1", "status", "promoted", "promoted_skill", "writer", "name", "writer");
        try {
            app.db().execute("INSERT INTO skill_candidates(id,status,data_json,created_at,updated_at) VALUES(?,?,?,?,?)",
                    candidate.get("id"), "promoted", Json.dumps(candidate), Util.now(), Util.now());
        } catch (Exception e) {
            fail(e);
        }
        List<Map<String, Object>> skills = app.skills();
        skills.get(0).put("candidate_id", candidate.get("id"));
        app.db().setJson("skills", skills);
        rpcMap("skill_candidate.quarantine", m("candidate_id", candidate.get("id"), "reason", "Faulty steps"));
        Map<String, Object> updated = app.skills().stream().filter(s -> "writer".equals(s.get("name"))).findFirst().orElseThrow();
        assertEquals(false, updated.get("enabled"));
        RpcFault ex = assertThrows(RpcFault.class, () -> rpc("skill.set_enabled", m("name", "writer", "scope", "project", "enabled", true)));
        assertTrue(ex.rpcMessage().contains("Quarantined Skill cannot be enabled"));
    }

    @Test
    void modelTestNeverSendsSavedKeyToCustomEndpoint() {
        Map<String, Object> blocked = rpcMap("model_settings.test",
                m("provider", "qwen", "model", "qwen-test", "base_url", "https://api.example.invalid/v1"));
        assertEquals(false, blocked.get("success"));
        assertTrue(String.valueOf(blocked.get("error")).contains("官方 HTTPS"));
        Map<String, Object> blockedHttp = rpcMap("model_settings.test",
                m("provider", "qwen", "model", "qwen-test", "base_url", "http://dashscope.aliyuncs.com/compatible-mode/v1"));
        assertEquals(false, blockedHttp.get("success"));
    }

    @Test
    void modelRequestsAreDurableAndToolActivationSurvivesCheckpoint() throws Exception {
        String cid = String.valueOf(Json.toMap(rpcMap("conversation.create", new LinkedHashMap<>()).get("conversation")).get("id"));
        String rid = "run-activate";
        String stamp = Util.now();
        app.db().execute("INSERT INTO runs VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                rid, cid, "running", "Find memory tools", stamp, stamp, stamp, null, null, null, null, null, null, null, null, "normal");
        String[] calls = {"1", "2"};
        ModelInvoker fake = (messages, extra, base, textDelta, reasoningDelta) -> {
            if ("1".equals(calls[0])) {
                calls[0] = "2";
                return new ModelClient.ModelReply("", null,
                        List.of(m("id", "find-tools", "name", "tool_catalog", "arguments", m("query", "memory"))),
                        m("input_tokens", 100, "output_tokens", 10, "total_tokens", 110));
            }
            return new ModelClient.ModelReply("Found tools", null, new ArrayList<>(),
                    m("input_tokens", 120, "output_tokens", 10, "total_tokens", 130));
        };
        app.executeRunForTest(rid, null, fake);
        Map<String, Object> checkpoint = app.checkpointsForTest(rid);
        assertTrue(((List<?>) Json.toMap(checkpoint.get("state")).get("activated_tools")).contains("memory_read"));
        Map<String, Object> trace = rpcMap("trace.get", m("run_id", rid, "include_model_requests", true));
        long requests = ((List<?>) trace.get("events")).stream().filter(e -> "model_request".equals(Json.toMap(e).get("type"))).count();
        assertEquals(2, requests);
    }

    @Test
    void emptyToolOutputIsSentAsEmptyStringNotJsonNull() throws Exception {
        String cid = String.valueOf(Json.toMap(rpcMap("conversation.create", new LinkedHashMap<>()).get("conversation")).get("id"));
        String rid = "run-empty-tool";
        String stamp = Util.now();
        app.db().execute("INSERT INTO runs VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                rid, cid, "running", "List empty workspace", stamp, stamp, stamp, null, null, null, null, null, null, null, null, "normal");
        List<List<Map<String, Object>>> seen = new ArrayList<>();
        String[] calls = {"1", "2"};
        ModelInvoker fake = (messages, extra, base, textDelta, reasoningDelta) -> {
            seen.add(new ArrayList<>(messages));
            if ("1".equals(calls[0])) {
                calls[0] = "2";
                return new ModelClient.ModelReply("", null,
                        List.of(m("id", "list-1", "name", "list_files", "arguments", m("path", "."))),
                        m("input_tokens", 10, "output_tokens", 2, "total_tokens", 12));
            }
            return new ModelClient.ModelReply("The workspace is empty", null, new ArrayList<>(),
                    m("input_tokens", 12, "output_tokens", 4, "total_tokens", 16));
        };
        app.executeRunForTest(rid, null, fake);
        Map<String, Object> toolMessage = seen.get(1).stream()
                .filter(item -> "tool".equals(item.get("role"))).findFirst().orElseThrow();
        // 工具成功但输出为空：content 必须是空字符串，null 会被 OpenAI 兼容网关拒绝（400）。
        assertEquals("", toolMessage.get("content"));
        assertNotNull(toolMessage.get("content"));
    }

    @Test
    void multiStepUsageIsAggregatedPerStepAndTraceCountsSteps() throws Exception {
        String cid = String.valueOf(Json.toMap(rpcMap("conversation.create", new LinkedHashMap<>()).get("conversation")).get("id"));
        String rid = "run-usage-steps";
        String stamp = Util.now();
        app.db().execute("INSERT INTO runs VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                rid, cid, "running", "Two steps", stamp, stamp, stamp, null, null, null, null, null, null, null, null, "normal");
        String[] calls = {"1", "2"};
        ModelInvoker fake = (messages, extra, base, textDelta, reasoningDelta) -> {
            if ("1".equals(calls[0])) {
                calls[0] = "2";
                return new ModelClient.ModelReply("", null,
                        List.of(m("id", "c1", "name", "tool_catalog", "arguments", m("query", "memory"))),
                        m("input_tokens", 100, "output_tokens", 10, "total_tokens", 110));
            }
            return new ModelClient.ModelReply("Done", null, new ArrayList<>(),
                    m("input_tokens", 120, "output_tokens", 15, "total_tokens", 135));
        };
        app.executeRunForTest(rid, null, fake);
        Map<String, Object> trace = rpcMap("trace.get", m("run_id", rid));
        Map<String, Object> summary = Json.toMap(trace.get("usage_summary"));
        Map<String, Object> main = Json.toMap(summary.get("main_agent"));
        // 两步模型请求必须按 step 分别保留，不能互相覆盖。
        assertEquals(2, ((Number) main.get("model_calls")).intValue());
        assertEquals(245, ((Number) main.get("total_tokens")).intValue());
        assertEquals(220, ((Number) main.get("input_tokens")).intValue());
        assertEquals(25, ((Number) main.get("output_tokens")).intValue());
        assertEquals(2, ((Number) Json.toMap(trace.get("trace")).get("steps")).intValue());
        assertEquals(245, ((Number) Json.toMap(Json.toMap(trace.get("usage_summary")).get("provider_total")).get("total_tokens")).intValue());
    }

    @Test
    void traceGetHidesModelRequestPayloadByDefault() throws Exception {
        String cid = String.valueOf(Json.toMap(rpcMap("conversation.create", new LinkedHashMap<>()).get("conversation")).get("id"));
        String rid = "run-hide";
        String stamp = Util.now();
        app.db().execute("INSERT INTO runs VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                rid, cid, "completed", "Hide", stamp, stamp, stamp, stamp, null, "completed", null, null, null, null, null, "normal");
        insertEvent(rid, 1, "model_request", m("step", 1, "request", m("messages", List.of()), "request_sha256", "x"));
        Map<String, Object> trace = rpcMap("trace.get", m("run_id", rid));
        Map<String, Object> event = Json.toMap(((List<?>) trace.get("events")).get(0));
        assertFalse(event.containsKey("request"));
        Map<String, Object> traceWith = rpcMap("trace.get", m("run_id", rid, "include_model_requests", true));
        assertTrue(Json.toMap(((List<?>) traceWith.get("events")).get(0)).containsKey("request"));
    }

    @Test
    void runInterruptAndRecoverFlow() {
        Map<String, Object> conversation = Json.toMap(rpcMap("conversation.create", new LinkedHashMap<>()).get("conversation"));
        String cid = String.valueOf(conversation.get("id"));
        Map<String, Object> send = rpcMap("conversation.send", m("conversation_id", cid, "content", "hello", "mode", "normal"));
        String rid = String.valueOf(Json.toMap(send.get("run")).get("id"));
        RpcFault ex = assertThrows(RpcFault.class, () -> rpc("run.recover", m("run_id", rid)));
        assertEquals(-32001, ex.code());
        assertTrue(ex.rpcMessage().contains("not recoverable"));
        Map<String, Object> listed = rpcMap("run.list", m("conversation_id", cid));
        assertEquals(1, ((List<?>) listed.get("runs")).size());
        Map<String, Object> got = rpcMap("run.get", m("run_id", rid));
        assertEquals("completed", Json.toMap(got.get("run")).get("status"));
    }

    @Test
    void taskSpecReviseAndPlanDecisionViaRpc() {
        String cid = String.valueOf(Json.toMap(rpcMap("conversation.create", new LinkedHashMap<>()).get("conversation")).get("id"));
        Map<String, Object> task = app.taskServiceForTest().create("Plan", "Goal", "", List.of(m("title", "Step 1")),
                List.of("c1"), List.of("ok"), cid, null, "pending");
        Map<String, Object> revised = Json.toMap(rpcMap("task.spec_revise", m("task_id", task.get("id"), "goal", "New goal")).get("task"));
        assertEquals("New goal", revised.get("goal"));
        Map<String, Object> accepted = Json.toMap(rpcMap("task.plan_accept", m("task_id", task.get("id"))).get("task"));
        assertEquals("active", accepted.get("status"));
        RpcFault ex = assertThrows(RpcFault.class, () -> rpc("task.plan_reject", m("task_id", task.get("id"))));
        assertEquals(-32001, ex.code());
    }
}
