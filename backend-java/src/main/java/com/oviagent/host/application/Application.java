package com.oviagent.host.application;

import com.oviagent.host.OviAgentProperties;
import com.oviagent.host.agent.AgentTools;
import com.oviagent.host.agent.ComputerClient;
import com.oviagent.host.agent.McpManager;
import com.oviagent.host.agent.ModelClient;
import com.oviagent.host.agent.ModelInvoker;
import com.oviagent.host.agent.ToolExecutor;
import com.oviagent.host.core.CheckpointStore;
import com.oviagent.host.core.ComputerGuard;
import com.oviagent.host.core.ContextManager;
import com.oviagent.host.core.EvidenceStore;
import com.oviagent.host.core.KnowledgeScan;
import com.oviagent.host.core.MemorySearch;
import com.oviagent.host.core.MemoryService;
import com.oviagent.host.core.PermissionRules;
import com.oviagent.host.core.RunInsights;
import com.oviagent.host.core.RuntimePolicy;
import com.oviagent.host.core.Sandbox;
import com.oviagent.host.core.SecretStore;
import com.oviagent.host.core.TaskService;
import com.oviagent.host.core.WikiService;
import com.oviagent.host.database.Database;
import com.oviagent.host.database.Row;
import com.oviagent.host.server.Hub;
import com.oviagent.host.server.RpcFault;
import com.oviagent.host.skill.SkillAnalysis;
import com.oviagent.host.skill.SkillHost;
import com.oviagent.host.skill.SkillLearningService;
import com.oviagent.host.skill.SkillRSI;
import com.oviagent.host.skill.SkillRuntime;
import com.oviagent.host.skill.SkillTrialRunner;
import com.oviagent.host.skill.SkillTrials;
import com.oviagent.host.util.Json;
import com.oviagent.host.util.Util;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * 统一编排 RPC、Agent Run、审批与持久化服务的 Host 入口
 * 负责 70 个 RPC 方法的分发、Run 执行循环、审批与自动化调度。
 */
@Component
public class Application implements SkillHost, ToolExecutor.Services {

    private static final Logger log = LoggerFactory.getLogger(Application.class);

    public static final String VERSION = "0.1.0";

    /** 对外契约：70 个 RPC 方法名（含 extension.import.preview 与 extension.import.apply）。 */
    public static final List<String> RPC_METHODS = List.of(
            "system.info", "system.restart",
            "model_settings.get", "model_settings.update", "model_settings.test",
            "conversation.list", "conversation.get", "conversation.search", "conversation.create",
            "conversation.send", "conversation.rename", "conversation.delete",
            "run.list", "run.get", "run.cancel", "run.interrupt", "run.recover", "trace.get",
            "automation.list", "automation.get", "automation.create", "automation.pause",
            "automation.resume", "automation.cancel",
            "approval.list", "approval.get", "approval.approve", "approval.deny",
            "artifact.list", "artifact.get",
            "memory.list", "memory.propose", "memory.revise", "memory.approve", "memory.quarantine", "memory.history",
            "wiki.list", "wiki.get", "wiki.propose", "wiki.approve", "wiki.quarantine", "wiki.history",
            "skill_candidate.review", "skill_candidate.quarantine",
            "task.list", "task.get", "task.spec_revise", "task.plan_accept", "task.plan_reject",
            "computer.status", "computer.request_permission", "computer.latest_observation",
            "extension.list", "extension.import.preview", "extension.import.apply",
            "skill_rsi.start", "skill_rsi.history", "skill_rsi.dataset", "skill_rsi.monitor",
            "skill_rsi.cancel", "skill_rsi.review", "skill_rsi.rollback",
            "skill.install", "skill.history", "skill.restore", "skill.set_enabled", "skill.delete",
            "mcp.add", "mcp.set_enabled", "mcp.delete"
    );

    private static final Pattern PROVIDER_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern SKILL_NAME_PATTERN = Pattern.compile("[a-z0-9]+(?:-[a-z0-9]+)*");
    private static final Pattern GITHUB_REPO = Pattern.compile("(?:https://github\\.com/)?([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+?)(?:\\.git)?/?");

    private final OviAgentProperties settings;
    private final Hub hub;
    private final Map<String, Function<Map<String, Object>, Object>> handlers = new LinkedHashMap<>();

    private Database db;
    private SecretStore secrets;
    private McpManager mcpManager;
    private ComputerClient computer;
    private ContextManager contextManager;
    private CheckpointStore checkpoints;
    private MemoryService memoryService;
    private TaskService taskService;
    private WikiService wikiService;
    private EvidenceStore evidence;
    private SkillLearningService skillLearning;
    private SkillRSI rsi;
    private PermissionRules permissionRules;
    private ComputerGuard computerGuard;
    private RuntimePolicy.RunBudget runBudget;

    private final Map<String, CompletableFuture<Boolean>> approvalWaiters = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Map<String, Object>>> running = new ConcurrentHashMap<>();
    private final Set<Future<?>> backgroundTasks = ConcurrentHashMap.newKeySet();
    private final Set<String> triggeringAutomations = ConcurrentHashMap.newKeySet();
    private final ExecutorService executor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "ovi-worker");
        t.setDaemon(true);
        return t;
    });
    private final ExecutorService backgroundExecutor = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "ovi-background");
        t.setDaemon(true);
        return t;
    });
    private volatile boolean automationRunning = false;
    private Thread automationThread;
    private volatile boolean closed = false;

    public Application(OviAgentProperties settings, Hub hub) {
        this.settings = settings;
        this.hub = hub;
    }

    // ================================================================ lifecycle

    @PostConstruct
    public void start() {
        settings.ensureDirs();
        this.db = new Database(settings.database());
        this.secrets = new SecretStore(settings.getDataDir().resolve("settings"));
        this.mcpManager = new McpManager(settings.getWorkspaceDir());
        this.computer = new ComputerClient(settings, this::storeObservation);
        this.contextManager = new ContextManager(db);
        this.checkpoints = new CheckpointStore(db);
        MemorySearch.EmbeddingAdapter embedding = null;
        if (settings.getMemoryEmbeddingModel() != null && !settings.getMemoryEmbeddingModel().isBlank()
                && settings.getMemoryEmbeddingApiKey() != null && !settings.getMemoryEmbeddingApiKey().isBlank()) {
            embedding = new MemorySearch.OpenAIEmbeddingAdapter(settings.getMemoryEmbeddingBaseUrl(),
                    settings.getMemoryEmbeddingApiKey(), settings.getMemoryEmbeddingModel());
        }
        this.memoryService = new MemoryService(db, 50, embedding);
        this.taskService = new TaskService(db);
        this.wikiService = new WikiService(db, settings.getWorkspaceDir());
        this.evidence = new EvidenceStore(db);
        this.skillLearning = new SkillLearningService(db);
        this.rsi = new SkillRSI(this);
        this.permissionRules = new PermissionRules(db, secrets.permissionSigningKey());
        this.computerGuard = new ComputerGuard();
        this.runBudget = new RuntimePolicy.RunBudget(new RuntimePolicy.RunBudgetConfig(
                settings.getRunWarningTokens(), settings.getRunFinalizationTokens(), settings.getRunHardTokens(),
                settings.getRunWarningModelCalls(), settings.getRunFinalizationModelCalls(), settings.getRunHardModelCalls()));
        try {
            db.initialize();
        } catch (SQLException e) {
            throw new IllegalStateException("Database initialization failed", e);
        }
        rsi.initialize();
        memoryService.initialize();
        memoryService.migrateUnreviewed();
        migrateUserSkills();
        skillLearning.scanCompletedRuns(skills(), 100);
        Map<String, Object> mcp = mcpConfig();
        mcpManager.start(serverList(mcp));
        if (settings.isComputerEnabled()) computer.start();
        restoreAutomationRuns();
        startAutomationLoop();
        registerHandlers();
        hub.setDispatcher((method, params) -> {
            Function<Map<String, Object>, Object> fn = handlers.get(method);
            if (fn == null) throw new Hub.MethodNotFound(method);
            return fn.apply(params == null ? new LinkedHashMap<>() : params);
        });
        hub.configureWebGuard(settings.getWebDir() == null ? null : settings.getWebDir().toString(), settings.getAllowedOrigins());
        log.info("Ovi-Agent Host (Java) started; data dir={} db={}", settings.getDataDir(), settings.database());
    }

    @PreDestroy
    public void close() {
        closed = true;
        automationRunning = false;
        if (automationThread != null) {
            automationThread.interrupt();
            try {
                automationThread.join(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            automationThread = null;
        }
        for (CompletableFuture<Boolean> waiter : approvalWaiters.values()) {
            if (!waiter.isDone()) waiter.complete(false);
        }
        for (String approvalId : new ArrayList<>(approvalWaiters.keySet())) {
            try {
                cancelApproval(approvalId);
            } catch (Exception ignored) {
            }
        }
        for (CompletableFuture<Map<String, Object>> future : running.values()) {
            future.cancel(true);
        }
        for (Future<?> task : backgroundTasks) task.cancel(true);
        try {
            mcpManager.close();
        } catch (Exception ignored) {
        }
        try {
            computer.close();
        } catch (Exception ignored) {
        }
        executor.shutdownNow();
        backgroundExecutor.shutdownNow();
        try {
            backgroundExecutor.awaitTermination(5, TimeUnit.SECONDS);
            executor.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        log.info("Ovi-Agent Host (Java) stopped");
    }

    // ================================================================ RPC registry

    private void registerHandlers() {
        handlers.put("system.info", this::systemInfo);
        handlers.put("system.restart", this::systemRestart);
        handlers.put("model_settings.get", p -> modelView());
        handlers.put("model_settings.update", this::modelSettingsUpdate);
        handlers.put("model_settings.test", this::modelSettingsTest);
        handlers.put("conversation.list", this::conversationList);
        handlers.put("conversation.get", this::conversationGet);
        handlers.put("conversation.search", this::conversationSearch);
        handlers.put("conversation.create", this::conversationCreate);
        handlers.put("conversation.send", this::conversationSend);
        handlers.put("conversation.rename", this::conversationRename);
        handlers.put("conversation.delete", this::conversationDelete);
        handlers.put("run.list", this::runList);
        handlers.put("run.get", this::runGet);
        handlers.put("run.cancel", this::runCancel);
        handlers.put("run.interrupt", this::runInterrupt);
        handlers.put("run.recover", this::runRecover);
        handlers.put("trace.get", this::traceGet);
        handlers.put("automation.list", this::automationList);
        handlers.put("automation.get", this::automationGet);
        handlers.put("automation.create", this::automationCreate);
        handlers.put("automation.pause", p -> automationState(str(required(p, "automation_id")), "paused"));
        handlers.put("automation.resume", p -> automationState(str(required(p, "automation_id")), "active"));
        handlers.put("automation.cancel", p -> automationState(str(required(p, "automation_id")), "cancelled"));
        handlers.put("approval.list", this::approvalList);
        handlers.put("approval.get", this::approvalGet);
        handlers.put("approval.approve", p -> resolveApproval(str(required(p, "approval_id")), true, str(p.getOrDefault("scope", "once"))));
        handlers.put("approval.deny", p -> resolveApproval(str(required(p, "approval_id")), false, str(p.getOrDefault("scope", "once"))));
        handlers.put("artifact.list", this::artifactList);
        handlers.put("artifact.get", this::artifactGet);
        handlers.put("memory.list", p -> memoryService.list());
        handlers.put("memory.propose", this::memoryPropose);
        handlers.put("memory.revise", this::memoryRevise);
        handlers.put("memory.approve", this::memoryApprove);
        handlers.put("memory.quarantine", this::memoryQuarantine);
        handlers.put("memory.history", this::memoryHistory);
        handlers.put("wiki.list", this::wikiList);
        handlers.put("wiki.get", this::wikiGet);
        handlers.put("wiki.propose", this::wikiPropose);
        handlers.put("wiki.approve", this::wikiApprove);
        handlers.put("wiki.quarantine", this::wikiQuarantine);
        handlers.put("wiki.history", this::wikiHistory);
        handlers.put("skill_candidate.review", this::skillCandidateReview);
        handlers.put("skill_candidate.quarantine", this::skillCandidateQuarantine);
        handlers.put("task.list", this::taskList);
        handlers.put("task.get", this::taskGet);
        handlers.put("task.spec_revise", this::taskSpecRevise);
        handlers.put("task.plan_accept", p -> taskDecision(str(required(p, "task_id")), true));
        handlers.put("task.plan_reject", p -> taskDecision(str(required(p, "task_id")), false));
        handlers.put("computer.status", p -> computer.status());
        handlers.put("computer.request_permission", this::computerRequestPermission);
        handlers.put("computer.latest_observation", this::computerLatestObservation);
        handlers.put("extension.list", this::extensionList);
        handlers.put("extension.import.preview", this::extensionImportPreview);
        handlers.put("extension.import.apply", this::extensionImportApply);
        handlers.put("skill_rsi.start", rsiRpc(rsi::start));
        handlers.put("skill_rsi.history", rsiRpc(rsi::history));
        handlers.put("skill_rsi.dataset", rsiRpc(this::rsiDataset));
        handlers.put("skill_rsi.monitor", rsiRpc(rsi::monitor));
        handlers.put("skill_rsi.cancel", rsiRpc(rsi::cancel));
        handlers.put("skill_rsi.review", rsiRpc(rsi::review));
        handlers.put("skill_rsi.rollback", rsiRpc(rsi::rollback));
        handlers.put("skill.install", this::skillInstall);
        handlers.put("skill.history", this::skillHistory);
        handlers.put("skill.restore", this::skillRestore);
        handlers.put("skill.set_enabled", this::skillSetEnabled);
        handlers.put("skill.delete", this::skillDelete);
        handlers.put("mcp.add", this::mcpAdd);
        handlers.put("mcp.set_enabled", this::mcpSetEnabled);
        handlers.put("mcp.delete", this::mcpDelete);
    }

    private Map<String, Object> rsiDataset(Map<String, Object> params) {
        return rsi.dataset(params);
    }

    private Function<Map<String, Object>, Object> rsiRpc(Function<Map<String, Object>, Object> inner) {
        return params -> {
            try {
                return inner.apply(params);
            } catch (IllegalArgumentException | SkillLearningService.KeyNotFoundException e) {
                throw new RpcFault(-32602, e.getMessage());
            }
        };
    }

    public Object call(String method, Map<String, Object> params) {
        Function<Map<String, Object>, Object> fn = handlers.get(method);
        if (fn == null) throw new RpcFault(-32603, "RPC method not implemented: " + method);
        return fn.apply(params == null ? new LinkedHashMap<>() : params);
    }

    public Object callSafe(String method, Map<String, Object> params) {
        Function<Map<String, Object>, Object> fn = handlers.get(method);
        return fn == null ? null : fn.apply(params == null ? new LinkedHashMap<>() : params);
    }

    public Set<String> implementedMethods() {
        return Collections.unmodifiableSet(handlers.keySet());
    }

    /** RPC handler 的注册键集合（供测试断言与契约核对）。 */
    public Set<String> handlerKeys() {
        return Collections.unmodifiableSet(handlers.keySet());
    }

    /** 若实现了该 RPC 方法则返回其 handler 函数，否则返回 null。 */
    public Function<Map<String, Object>, Object> handler(String method) {
        return handlers.get(method);
    }

    // ================================================================ helpers

    private static Object required(Map<String, Object> params, String key) {
        Object value = params == null ? null : params.get(key);
        if (value == null || (value instanceof String s && s.strip().isEmpty())) {
            throw new RpcFault(-32602, "Missing or invalid parameter: " + key);
        }
        return value;
    }

    private static String requiredStr(Map<String, Object> params, String key) {
        return String.valueOf(required(params, key));
    }

    static String titleFromFirstMessage(String content) {
        String firstLine = "";
        for (String line : (content == null ? "" : content).split("\n", -1)) {
            if (!line.strip().isEmpty()) {
                firstLine = line.strip();
                break;
            }
        }
        String title = firstLine.replaceAll("\\s+", " ");
        if (title.isEmpty()) return "新对话";
        if (title.length() > 40) return title.substring(0, 40).strip() + "…";
        return title.strip();
    }

    private void broadcast(String method, Map<String, Object> params) {
        hub.broadcast(method, params);
    }

    private static int intParam(Map<String, Object> params, String key, int def) {
        Object v = params == null ? null : params.get(key);
        if (v == null) return def;
        if (v instanceof Number n) return n.intValue();
        try {
            return (int) Double.parseDouble(String.valueOf(v));
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static String str(Object v) {
        return v == null ? "" : String.valueOf(v);
    }

    private static Map<String, Object> mapOf(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) out.put(String.valueOf(kv[i]), kv[i + 1]);
        return out;
    }

    private static String clip(String text, int max) {
        if (text == null) return "";
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static String tail(String text, int max) {
        if (text == null) return "";
        return text.length() <= max ? text : text.substring(text.length() - max);
    }

    // ================================================================ system

    public Map<String, Object> systemInfo(Map<String, Object> params) {
        Row legacy = null;
        try {
            legacy = db.fetchOne("SELECT COUNT(*) AS n FROM permission_rules WHERE "
                    + "json_extract(matcher_json, '$.version') IS NULL OR json_extract(matcher_json, '$.version')!=2");
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        String platform = Sandbox.platform();
        boolean darwin = "darwin".equals(platform);
        Map<String, Object> capabilities = new LinkedHashMap<>();
        capabilities.put("workspace_sandbox", darwin ? "macos-seatbelt" : "unavailable");
        capabilities.put("shell_workspace", darwin);
        capabilities.put("mcp_workspace", darwin);
        capabilities.put("host_process", true);
        List<String> methods = new ArrayList<>(handlers.keySet());
        methods.sort(String::compareTo);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", "Ovi-Agent");
        out.put("version", VERSION);
        out.put("provider", settings.getProvider());
        out.put("model", settings.getModel());
        out.put("database", settings.database().toString());
        out.put("workspace", settings.getWorkspaceDir().toString());
        out.put("platform", platform);
        out.put("rpc_methods", methods);
        out.put("legacy_permission_rules_needing_review", legacy == null ? 0 : legacy.intVal("n", 0));
        out.put("execution_capabilities", capabilities);
        return out;
    }

    public Map<String, Object> systemRestart(Map<String, Object> params) {
        List<String> active = new ArrayList<>();
        for (Map.Entry<String, CompletableFuture<Map<String, Object>>> e : running.entrySet()) {
            if (!e.getValue().isDone()) active.add(e.getKey());
        }
        active.addAll(rsi.tasks.keySet());
        if (!active.isEmpty()) {
            throw new RpcFault(-32001, "Host restart is blocked by active runs", mapOf("run_ids", active));
        }
        mcpManager.close();
        computer.close();
        mcpManager = new McpManager(settings.getWorkspaceDir());
        mcpManager.start(serverList(mcpConfig()));
        computer = new ComputerClient(settings, this::storeObservation);
        if (settings.isComputerEnabled()) computer.start();
        return mapOf("accepted", true);
    }

    // ================================================================ model settings

    private Map<String, Object> modelSettings() {
        Object saved = db.getJson("model_settings", new LinkedHashMap<>());
        return saved instanceof Map<?, ?> m ? Json.toMap(m) : new LinkedHashMap<>();
    }

    @Override
    public Map<String, Object> activeModelConfig() {
        Map<String, Object> saved = modelSettings();
        String provider = saved.get("default_provider") == null ? settings.getProvider() : String.valueOf(saved.get("default_provider"));
        Map<String, Object> item = new LinkedHashMap<>();
        if (saved.get("providers") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m && provider.equals(m.get("provider"))) {
                    item = Json.toMap(m);
                    break;
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provider", provider);
        out.putAll(item);
        out.put("api_key", secrets.get(provider));
        return out;
    }

    private Map<String, Object> roleModelConfig(String role) {
        Map<String, Object> saved = modelSettings();
        Map<String, Object> roleSettings = saved.get(role) instanceof Map<?, ?> m ? Json.toMap(m) : mapOf("enabled", true, "inherit_main", true);
        if (Boolean.FALSE.equals(roleSettings.getOrDefault("enabled", true))) return null;
        Map<String, Object> main = activeModelConfig();
        if (!Boolean.FALSE.equals(roleSettings.getOrDefault("inherit_main", true))) return main;
        String provider = roleSettings.get("provider") == null ? null : String.valueOf(roleSettings.get("provider"));
        Map<String, Object> item = new LinkedHashMap<>();
        if (saved.get("providers") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m && provider != null && provider.equals(m.get("provider"))) {
                    item = Json.toMap(m);
                    break;
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("provider", provider);
        out.putAll(item);
        out.put("model", roleSettings.get("model") != null ? roleSettings.get("model") : item.get("model"));
        out.put("api_key", provider == null ? "" : secrets.get(provider));
        return out;
    }

    private Map<String, Object> modelView() {
        Map<String, Object> saved = modelSettings();
        String defaultProvider = saved.get("default_provider") == null ? settings.getProvider() : String.valueOf(saved.get("default_provider"));
        Map<String, Map<String, Object>> known = new LinkedHashMap<>();
        if (saved.get("providers") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m && m.get("provider") != null) known.put(String.valueOf(m.get("provider")), Json.toMap(m));
            }
        }
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put("openai", "OpenAI");
        labels.put("qwen", "Qwen");
        labels.put("deepseek", "DeepSeek");
        labels.put("anthropic", "Anthropic");
        List<Map<String, Object>> providers = new ArrayList<>();
        for (Map.Entry<String, String> e : labels.entrySet()) {
            String name = e.getKey();
            Map<String, Object> item = known.getOrDefault(name, new LinkedHashMap<>());
            String secret = secrets.get(name);
            boolean configured = (secret != null && !secret.isEmpty()) || (name.equals(settings.getProvider()) && settings.getApiKey() != null && !settings.getApiKey().isEmpty());
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("provider", name);
            p.put("label", e.getValue());
            p.put("model", item.get("model") != null && !String.valueOf(item.get("model")).isEmpty() ? item.get("model")
                    : (name.equals(settings.getProvider()) ? settings.getModel() : ""));
            p.put("base_url", item.get("base_url") != null && !String.valueOf(item.get("base_url")).isEmpty() ? item.get("base_url")
                    : (name.equals(settings.getProvider()) ? settings.getBaseUrl() : null));
            p.put("api_style", item.get("api_style") != null ? item.get("api_style")
                    : ("anthropic".equals(name) ? "anthropic_messages" : "chat_completions"));
            p.put("configured", configured);
            p.put("key_source", (secret != null && !secret.isEmpty()) ? secrets.source(name) : (configured ? "environment" : "none"));
            providers.add(p);
        }
        Map<String, Object> roleDefault = mapOf("enabled", true, "inherit_main", true, "provider", null, "model", null);
        Map<String, Map<String, Object>> roles = new LinkedHashMap<>();
        for (String key : List.of("reflection", "maintenance", "summary", "skill_learning")) {
            Map<String, Object> v = saved.get(key) instanceof Map<?, ?> m ? Json.toMap(m) : new LinkedHashMap<>(roleDefault);
            v.putIfAbsent("enabled", true);
            v.putIfAbsent("inherit_main", true);
            v.putIfAbsent("provider", null);
            v.putIfAbsent("model", null);
            roles.put(key, v);
        }
        String activeModel = "";
        for (Map<String, Object> p : providers) if (defaultProvider.equals(p.get("provider"))) activeModel = str(p.get("model"));
        Map<String, Object> activeRoles = new LinkedHashMap<>();
        activeRoles.put("main", mapOf("enabled", true, "provider", defaultProvider, "model", activeModel));
        for (Map.Entry<String, Map<String, Object>> e : roles.entrySet()) {
            Map<String, Object> v = e.getValue();
            boolean inherit = !Boolean.FALSE.equals(v.getOrDefault("inherit_main", true));
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("enabled", v.get("enabled"));
            r.put("provider", inherit ? defaultProvider : v.get("provider"));
            r.put("model", inherit ? activeModel : v.get("model"));
            activeRoles.put(e.getKey(), r);
        }
        boolean restartRequired = false;
        for (Map<String, Object> item : serverList(mcpConfig())) {
            if (!Boolean.FALSE.equals(item.getOrDefault("enabled", true)) && !mcpManager.servers.containsKey(String.valueOf(item.get("name")))) {
                restartRequired = true;
                break;
            }
        }
        List<String> blockedBy = new ArrayList<>();
        for (Map.Entry<String, CompletableFuture<Map<String, Object>>> e : running.entrySet()) {
            if (!e.getValue().isDone()) blockedBy.add(e.getKey());
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("default_provider", defaultProvider);
        out.put("providers", providers);
        out.putAll(roles);
        out.put("active_provider", defaultProvider);
        out.put("active_model", activeModel);
        out.put("active_roles", activeRoles);
        out.put("restart_required", restartRequired);
        out.put("restart_supported", true);
        out.put("restart_blocked_by_run_ids", blockedBy);
        out.put("can_restart", blockedBy.isEmpty());
        return out;
    }

    private Map<String, Object> modelSettingsUpdate(Map<String, Object> params) {
        Set<String> allowed = Set.of("openai", "qwen", "deepseek", "anthropic");
        String provider = requiredStr(params, "default_provider");
        if (!allowed.contains(provider) || !(params.get("providers") instanceof List<?> providerList)) {
            throw new RpcFault(-32602, "Invalid model settings");
        }
        List<Map<String, Object>> clean = new ArrayList<>();
        for (Object raw : providerList) {
            if (!(raw instanceof Map<?, ?> im)) throw new RpcFault(-32602, "Unsupported provider");
            Map<String, Object> item = Json.toMap(im);
            Object itemProvider = item.get("provider");
            if (itemProvider == null || !allowed.contains(String.valueOf(itemProvider))) {
                throw new RpcFault(-32602, "Unsupported provider");
            }
            Map<String, Object> row = new LinkedHashMap<>(item);
            Object secret = row.remove("api_key");
            if (secret != null && !String.valueOf(secret).isEmpty()) {
                try {
                    secrets.set(String.valueOf(itemProvider), String.valueOf(secret));
                } catch (IllegalStateException e) {
                    throw new RpcFault(-32001, e.getMessage());
                }
            }
            clean.add(row);
        }
        Map<String, Object> saved = new LinkedHashMap<>();
        saved.put("default_provider", provider);
        saved.put("providers", clean);
        for (String key : List.of("reflection", "maintenance", "summary", "skill_learning")) {
            Object v = params.get(key);
            saved.put(key, v != null ? v : mapOf("enabled", true, "inherit_main", true, "provider", null, "model", null));
        }
        db.setJson("model_settings", saved);
        return modelView();
    }

    private Map<String, Object> modelSettingsTest(Map<String, Object> params) {
        long started = System.nanoTime();
        Map<String, Object> config = new LinkedHashMap<>(params);
        String provider = params.get("provider") == null ? settings.getProvider() : String.valueOf(params.get("provider"));
        Map<String, Object> saved = modelSettings();
        Map<String, Object> providerConfig = new LinkedHashMap<>();
        if (saved.get("providers") instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m && provider.equals(m.get("provider"))) {
                    providerConfig = Json.toMap(m);
                    break;
                }
            }
        }
        String baseUrl = config.get("base_url") != null && !String.valueOf(config.get("base_url")).isEmpty()
                ? String.valueOf(config.get("base_url"))
                : (providerConfig.get("base_url") != null && !String.valueOf(providerConfig.get("base_url")).isEmpty()
                ? String.valueOf(providerConfig.get("base_url")) : settings.getBaseUrl());
        Map<String, Set<String>> officialHosts = Map.of(
                "openai", Set.of("api.openai.com"),
                "qwen", Set.of("dashscope.aliyuncs.com", "dashscope-intl.aliyuncs.com", "dashscope-us.aliyuncs.com"),
                "deepseek", Set.of("api.deepseek.com"),
                "anthropic", Set.of("api.anthropic.com"));
        boolean official = isOfficialEndpoint(baseUrl, officialHosts.getOrDefault(provider, Set.of()));
        Object hasKey = config.get("api_key");
        if (hasKey == null || String.valueOf(hasKey).isEmpty()) {
            if (!official) {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("success", false);
                out.put("provider", provider);
                out.put("model", config.get("model") == null ? settings.getModel() : config.get("model"));
                out.put("duration_ms", 0);
                out.put("error", "已保存的 API Key 仅能发送到提供商官方 HTTPS 端点；自定义地址测试请单独输入 Key。");
                return out;
            }
            String stored = secrets.get(provider);
            config.put("api_key", stored != null && !stored.isEmpty() ? stored : (provider.equals(settings.getProvider()) ? settings.getApiKey() : ""));
        }
        config.put("base_url", baseUrl);
        boolean success;
        try {
            ModelClient client = new ModelClient(settings, config);
            client.complete(List.of(mapOf("role", "user", "content", "Reply with OK.")));
            success = true;
        } catch (Exception e) {
            success = false;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("success", success);
        out.put("provider", config.get("provider") == null ? settings.getProvider() : config.get("provider"));
        out.put("model", config.get("model") == null ? settings.getModel() : config.get("model"));
        out.put("duration_ms", Math.round((System.nanoTime() - started) / 1_000_000.0));
        return out;
    }

    private static boolean isOfficialEndpoint(String baseUrl, Set<String> hosts) {
        try {
            java.net.URI uri = java.net.URI.create(baseUrl);
            return "https".equals(uri.getScheme()) && uri.getHost() != null && hosts.contains(uri.getHost())
                    && uri.getRawUserInfo() == null && (uri.getPort() == -1 || uri.getPort() == 443);
        } catch (Exception e) {
            return false;
        }
    }

    // ================================================================ conversations

    private Map<String, Object> conversationView(Row row, int count) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", row.str("id"));
        out.put("title", row.str("title"));
        out.put("created_at", row.str("created_at"));
        out.put("updated_at", row.str("updated_at"));
        out.put("message_count", count);
        return out;
    }

    private Map<String, Object> conversationList(Map<String, Object> params) {
        int limit = Math.max(1, Math.min(intParam(params, "limit", 50), 200));
        try {
            List<Row> rows = db.fetchAll("SELECT c.*,COUNT(m.id) AS n FROM conversations c LEFT JOIN messages m ON m.conversation_id=c.id "
                    + "GROUP BY c.id ORDER BY c.updated_at DESC LIMIT ?", limit);
            List<Map<String, Object>> items = new ArrayList<>();
            for (Row r : rows) items.add(conversationView(r, r.intVal("n", 0)));
            return mapOf("conversations", items);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> conversationCreate(Map<String, Object> params) {
        String stamp = Util.now(), cid = Util.uid();
        String title = clip(params.get("title") == null || String.valueOf(params.get("title")).isEmpty()
                ? "新对话" : String.valueOf(params.get("title")).strip(), 120);
        try {
            db.execute("INSERT INTO conversations(id,title,created_at,updated_at) VALUES(?,?,?,?)", cid, title, stamp, stamp);
            Row row = db.fetchOne("SELECT * FROM conversations WHERE id=?", cid);
            return mapOf("conversation", conversationView(row, 0));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private Row requireConversation(String cid) {
        try {
            Row row = db.fetchOne("SELECT * FROM conversations WHERE id=?", cid);
            if (row == null) throw new RpcFault(-32000, "Conversation not found");
            return row;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> conversationGet(Map<String, Object> params) {
        String cid = requiredStr(params, "conversation_id");
        Row row = requireConversation(cid);
        try {
            List<Row> msgs = db.fetchAll("SELECT * FROM messages WHERE conversation_id=? ORDER BY id", cid);
            List<Map<String, Object>> messages = new ArrayList<>();
            for (Row m : msgs) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("role", m.str("role"));
                item.put("content", m.get("content"));
                item.put("name", m.get("name"));
                item.put("tool_call_id", m.get("tool_call_id"));
                com.fasterxml.jackson.databind.JsonNode calls = Json.loads(m.str("tool_calls_json"), Json.arr());
                item.put("tool_calls", calls == null || calls.isNull() ? new ArrayList<>() : Json.toJava(calls));
                item.put("reasoning", m.get("reasoning"));
                messages.add(item);
            }
            return mapOf("conversation", conversationView(row, messages.size()), "messages", messages);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> conversationSearch(Map<String, Object> params) {
        String query = requiredStr(params, "query").strip();
        if (query.isEmpty()) throw new RpcFault(-32602, "Search query is empty");
        int limit = Math.max(1, Math.min(intParam(params, "limit", 20), 100));
        try {
            List<Row> rows;
            if (query.length() >= 3) {
                rows = db.fetchAll("SELECT m.id AS message_id,m.conversation_id,c.title,m.role,m.content,m.created_at "
                                + "FROM messages_fts JOIN messages AS m ON m.id=messages_fts.rowid "
                                + "JOIN conversations AS c ON c.id=m.conversation_id "
                                + "WHERE messages_fts MATCH ? AND m.role IN ('user','assistant') "
                                + "ORDER BY m.id DESC LIMIT ?",
                        "\"" + query.replace("\"", "\"\"") + "\"", limit);
            } else {
                String escaped = query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
                rows = db.fetchAll("SELECT m.id AS message_id,m.conversation_id,c.title,m.role,m.content,m.created_at "
                                + "FROM messages AS m JOIN conversations AS c ON c.id=m.conversation_id "
                                + "WHERE m.content LIKE ? ESCAPE '\\' AND m.role IN ('user','assistant') "
                                + "ORDER BY m.id DESC LIMIT ?",
                        "%" + escaped + "%", limit);
            }
            List<Map<String, Object>> matches = new ArrayList<>();
            for (Row r : rows) {
                Map<String, Object> item = new LinkedHashMap<>(r);
                item.put("content", clip(str(r.get("content")), 1500));
                matches.add(item);
            }
            return mapOf("matches", matches);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> conversationRename(Map<String, Object> params) {
        String cid = requiredStr(params, "conversation_id");
        String title = clip(requiredStr(params, "title").strip(), 120);
        requireConversation(cid);
        try {
            db.execute("UPDATE conversations SET title=?,updated_at=? WHERE id=?", title, Util.now(), cid);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        Map<String, Object> out = conversationGet(mapOf("conversation_id", cid));
        out.put("messages", new ArrayList<>());
        return out;
    }

    private Map<String, Object> conversationDelete(Map<String, Object> params) {
        String cid = requiredStr(params, "conversation_id");
        requireConversation(cid);
        try {
            // 先停止并等待该会话的运行中 Run，避免删除后执行循环仍往已消失的会话写消息。
            for (Map.Entry<String, CompletableFuture<Map<String, Object>>> entry : new ArrayList<>(running.entrySet())) {
                CompletableFuture<Map<String, Object>> future = entry.getValue();
                if (future == null || future.isDone()) continue;
                Row run = db.fetchOne("SELECT conversation_id FROM runs WHERE id=?", entry.getKey());
                if (run != null && cid.equals(run.str("conversation_id"))) {
                    future.cancel(true);
                    try {
                        future.get(5, TimeUnit.SECONDS);
                    } catch (Exception ignored) {
                    }
                }
            }
            // 尚未开始执行的 pending Run 不再启动，直接标记取消，避免恢复后因会话已删除而失败。
            db.execute("UPDATE runs SET status='cancelled',stop_reason='conversation_deleted',updated_at=?,completed_at=? "
                    + "WHERE conversation_id=? AND status='pending'", Util.now(), Util.now(), cid);
            db.execute("UPDATE runs SET conversation_id=NULL WHERE conversation_id=?", cid);
            db.execute("UPDATE tasks SET data_json=json_set(data_json,'$.owner_conversation_id',NULL),updated_at=? "
                    + "WHERE json_extract(data_json,'$.owner_conversation_id')=?", Util.now(), cid);
            db.execute("DELETE FROM kv WHERE key=?", "conversation_summary:" + cid);
            db.execute("DELETE FROM permission_rules WHERE scope='conversation' AND scope_id=?", cid);
            db.execute("UPDATE automations SET data_json=json_set(data_json,'$.conversation_id',NULL),updated_at=? "
                    + "WHERE json_extract(data_json,'$.conversation_id')=?", Util.now(), cid);
            db.execute("DELETE FROM conversations WHERE id=?", cid);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return mapOf("deleted", true);
    }

    private void addMessage(String cid, Map<String, Object> message) {
        String stamp = Util.now();
        String role = str(message.get("role"));
        String autoTitle = "user".equals(role) ? titleFromFirstMessage(str(message.get("content"))) : "新对话";
        boolean titleChanged = false;
        try {
            db.transaction(c -> {
                int updated = Database.update(c,
                        "INSERT INTO messages(conversation_id,role,content,name,tool_call_id,tool_calls_json,reasoning,created_at) VALUES(?,?,?,?,?,?,?,?)",
                        cid, role, message.get("content"), message.get("name"), message.get("tool_call_id"),
                        Json.dumps(message.get("tool_calls") == null ? new ArrayList<>() : message.get("tool_calls")),
                        message.get("reasoning"), stamp);
                long lastId = 0;
                try (var keys = c.createStatement().executeQuery("SELECT last_insert_rowid()")) {
                    if (keys.next()) lastId = keys.getLong(1);
                }
                Database.update(c, "UPDATE conversations SET updated_at=? WHERE id=?", stamp, cid);
                if (!"新对话".equals(autoTitle)) {
                    Database.update(c,
                            "UPDATE conversations SET title=? WHERE id=? AND title='新对话' AND NOT EXISTS "
                                    + "(SELECT 1 FROM messages WHERE conversation_id=? AND role='user' AND id<?)",
                            autoTitle, cid, cid, lastId);
                }
                return null;
            });
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        // 标记标题是否被本次更新（简化：仅当更新生效时广播）
        if (!"新对话".equals(autoTitle)) {
            try {
                Row row = db.fetchOne("SELECT title FROM conversations WHERE id=?", cid);
                // 只有当首条用户消息设置了标题时才广播：检查这次插入的 message 是首个 user 消息
                Row first = db.fetchOne("SELECT id FROM messages WHERE conversation_id=? AND role='user' ORDER BY id LIMIT 1", cid);
                Row thisOne = db.fetchOne("SELECT MAX(id) AS id FROM messages WHERE conversation_id=?", cid);
                if (row != null && autoTitle.equals(row.str("title")) && first != null && thisOne != null
                        && first.longVal("id", -1) == thisOne.longVal("id", -2)) {
                    titleChanged = true;
                }
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }
        if (titleChanged) {
            broadcast("conversation.updated", mapOf("conversation_id", cid, "title", autoTitle));
        }
    }

    private Map<String, Object> newRun(String cid, String text, String mode, String recoveredFromRunId, String source,
                                       String sourceId, String scheduledFor, String triggeredAt) {
        String stamp = Util.now(), rid = Util.uid();
        Map<String, Object> run = new LinkedHashMap<>();
        run.put("id", rid);
        run.put("conversation_id", cid);
        run.put("status", "pending");
        run.put("user_message", text);
        run.put("created_at", stamp);
        run.put("started_at", null);
        run.put("updated_at", stamp);
        run.put("completed_at", null);
        run.put("error", null);
        run.put("stop_reason", null);
        run.put("recovered_from_run_id", recoveredFromRunId);
        run.put("source", source);
        run.put("source_id", sourceId);
        run.put("scheduled_for", scheduledFor);
        run.put("triggered_at", triggeredAt);
        run.put("mode", mode);
        try {
            db.execute("INSERT INTO runs VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                    run.get("id"), run.get("conversation_id"), run.get("status"), run.get("user_message"),
                    run.get("created_at"), run.get("started_at"), run.get("updated_at"), run.get("completed_at"),
                    run.get("error"), run.get("stop_reason"), run.get("recovered_from_run_id"), run.get("source"),
                    run.get("source_id"), run.get("scheduled_for"), run.get("triggered_at"), run.get("mode"));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return run;
    }

    private void saveRun(Map<String, Object> run) {
        try {
            db.execute("UPDATE runs SET status=?,started_at=?,updated_at=?,completed_at=?,error=?,stop_reason=? WHERE id=?",
                    run.get("status"), run.get("started_at"), run.get("updated_at"), run.get("completed_at"),
                    run.get("error"), run.get("stop_reason"), run.get("id"));
            if ("automation".equals(run.get("source"))) {
                db.execute("UPDATE automation_occurrences SET state=? WHERE run_id=?", run.get("status"), run.get("id"));
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        broadcast("run.status", mapOf("run_id", run.get("id"), "status", run.get("status")));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> emitEvent(Map<String, Object> run, String kind, Map<String, Object> data) {
        Map<String, Object> payload = data == null ? new LinkedHashMap<>() : new LinkedHashMap<>(data);
        Object step = payload.remove("step");
        try {
            Row row = db.fetchOne("SELECT COALESCE(MAX(sequence),0)+1 AS n FROM events WHERE run_id=?", run.get("id"));
            int sequence = row == null ? 1 : row.intVal("n", 1);
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("event_id", Util.uid());
            event.put("run_id", run.get("id"));
            event.put("conversation_id", run.get("conversation_id"));
            event.put("sequence", sequence);
            event.put("type", kind);
            event.put("event_time", Util.now());
            event.put("step", step);
            event.put("provider", settings.getProvider());
            event.put("model", settings.getModel());
            event.putAll(payload);
            db.execute("INSERT INTO events VALUES(?,?,?,?,?,?)",
                    event.get("event_id"), run.get("id"), event.get("sequence"), kind, event.get("event_time"), Json.dumps(event));
            // Keep the full model request in the durable log without flooding the UI.
            Map<String, Object> broadcastEvent = new LinkedHashMap<>(event);
            if ("model_request".equals(kind)) broadcastEvent.remove("request");
            broadcast("agent.event", broadcastEvent);
            return event;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> conversationSend(Map<String, Object> params) {
        String cid = requiredStr(params, "conversation_id");
        String content = requiredStr(params, "content");
        String mode = params.get("mode") == null ? "normal" : String.valueOf(params.get("mode"));
        if (!Set.of("normal", "plan").contains(mode)) throw new RpcFault(-32602, "mode must be normal or plan");
        requireConversation(cid);
        addMessage(cid, mapOf("role", "user", "content", content));
        Map<String, Object> run = newRun(cid, content, mode, null, null, null, null, null);
        Map<String, Object> result = executeRunAsync(run, null, null, null);
        Map<String, Object> finalMessage = (Map<String, Object>) result.get("final_message");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("conversation_id", cid);
        out.put("content", finalMessage == null ? null : finalMessage.get("content"));
        out.put("run", run);
        out.put("result", result);
        out.put("plan_task_id", result.get("plan_task_id"));
        return out;
    }

    /** 在线程池中执行 _execute_run 并等待结果（对应 asyncio.create_task + await）。 */
    private Map<String, Object> executeRunAsync(Map<String, Object> run, Map<String, Object> recoveryState,
                                                ModelInvoker trialModel, ToolExecutor trialExecutor) {
        CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
        running.put(String.valueOf(run.get("id")), future);
        executor.submit(() -> {
            try {
                Map<String, Object> result = executeRun(run, recoveryState, trialModel, trialExecutor, null);
                future.complete(result);
            } catch (Throwable t) {
                future.completeExceptionally(t);
            } finally {
                running.remove(String.valueOf(run.get("id")));
            }
        });
        try {
            return future.get();
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new RpcFault(-32001, "Run interrupted");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RpcFault rf) throw rf;
            if (cause instanceof RuntimeException re) throw re;
            throw new RuntimeException(cause);
        }
    }

    // ================================================================ _execute_run

    @SuppressWarnings("unchecked")
    private Map<String, Object> executeRun(Map<String, Object> run, Map<String, Object> recoveryState,
                                           ModelInvoker trialModel, ToolExecutor trialExecutor, Boolean unused) {
        // 新 Run 从会话历史组装上下文；恢复 Run 则从检查点继续，沿用已消耗的预算。
        run.put("status", "running");
        run.put("started_at", Util.now());
        run.put("updated_at", Util.now());
        saveRun(run);
        emitEvent(run, "agent_started", eventPayload(null, null, null, null));
        boolean readSkill = false;
        String runId = String.valueOf(run.get("id"));
        String conversationId = run.get("conversation_id") == null ? null : String.valueOf(run.get("conversation_id"));
        String mode = String.valueOf(run.getOrDefault("mode", "normal"));
        try {
            Map<String, Object> modelConfig = trialModel == null ? activeModelConfig() : new LinkedHashMap<>();
            ModelInvoker model = trialModel != null ? trialModel : new ModelClient(settings, modelConfig);
            ContextManager.ContextDecision contextDecision = null;
            List<Map<String, Object>> modelMessages;
            Map<String, Object> total = new LinkedHashMap<>();
            int startStep;
            String planTaskId = null;
            int modelCalls;
            if (recoveryState != null) {
                // Recovery resumes from model-facing messages and cumulative usage,
                // so the new run inherits its predecessor's budget and tool state.
                modelMessages = new ArrayList<>();
                if (recoveryState.get("model_messages") instanceof List<?> l) {
                    for (Object o : l) modelMessages.add(Json.toMap(o));
                }
                if (recoveryState.get("usage") instanceof Map<?, ?> m) total.putAll(Json.toMap(m));
                startStep = Math.max(1, RuntimePolicy.intVal(recoveryState.getOrDefault("next_step", 1)));
                planTaskId = recoveryState.get("plan_task_id") == null ? null : String.valueOf(recoveryState.get("plan_task_id"));
                modelCalls = recoveryState.get("model_calls") != null
                        ? RuntimePolicy.intVal(recoveryState.get("model_calls")) : Math.max(0, startStep - 1);
                Map<String, Object> eventData = eventPayload(null, null, null, null);
                eventData.put("inherited_usage", total);
                eventData.put("inherited_model_calls", modelCalls);
                eventData.put("recovered_from_run_id", run.get("recovered_from_run_id"));
                emitEvent(run, "run_recovered", eventData);
            } else {
                List<Map<String, Object>> history = conversationMessages(conversationId);
                List<Map<String, Object>> preparedHistory = historyForModel(history);
                String baseSystem = systemPrompt(mode);
                String taskContext = taskService.activeContext(conversationId, runId);
                List<String> userMessages = new ArrayList<>();
                for (Map<String, Object> message : preparedHistory) {
                    if ("user".equals(message.get("role"))) userMessages.add(clip(str(message.get("content")), 300));
                }
                String userMessage = str(run.get("user_message"));
                List<String> recentUserSource = new ArrayList<>(userMessages);
                if (!recentUserSource.isEmpty() && recentUserSource.get(recentUserSource.size() - 1).equals(clip(userMessage, 300))) {
                    recentUserSource.remove(recentUserSource.size() - 1);
                }
                List<String> recentUser = recentUserSource.size() > 3
                        ? recentUserSource.subList(recentUserSource.size() - 3, recentUserSource.size()) : recentUserSource;
                List<String> recallParts = new ArrayList<>();
                recallParts.add(clip(userMessage, 1000));
                recallParts.addAll(recentUser);
                recallParts.add(clip(taskContext, 500));
                String recallQuery = String.join("\n", recallParts);
                final Map<String, Object>[] decisionHolder = new Map[1];
                ContextManager.ContextDecision decision = contextManager.prepare(
                        conversationId, preparedHistory,
                        modelConfig.get("provider") != null ? String.valueOf(modelConfig.get("provider")) : settings.getProvider(),
                        modelConfig.get("model") != null ? String.valueOf(modelConfig.get("model")) : settings.getModel(),
                        baseSystem, memoryService.renderCore(), memoryService.recall(recallQuery),
                        wikiService.index(), taskContext, skillCatalog(skills()),
                        (source, previous) -> summarizeContext(source, previous, run));
                contextDecision = decision;
                modelMessages = new ArrayList<>(decision.messages);
                total.put("input_tokens", 0);
                total.put("output_tokens", 0);
                total.put("total_tokens", 0);
                startStep = 1;
                planTaskId = null;
                modelCalls = 0;
            }
            ToolExecutor tools = trialExecutor != null ? trialExecutor : new ToolExecutor(settings, this::requestApproval,
                    this::publishArtifact, this::remember, mcpManager, computer, this);
            if (recoveryState != null && recoveryState.get("activated_tools") instanceof List<?> l) {
                for (Object o : l) tools.activatedTools.add(String.valueOf(o));
            }
            String finalContent = "";
            int steps = startStep - 1;
            boolean budgetWarningEmitted = false;
            RuntimePolicy.RepeatedToolCallGuard repeatedCalls = new RuntimePolicy.RepeatedToolCallGuard();
            // 每轮固定按“预算检查 → 上下文准备 → 模型调用 → 工具执行 → 检查点”推进。
            boolean completedLoop = false;
            for (steps = startStep; steps <= settings.getMaxSteps(); steps++) {
                RuntimePolicy.BudgetDecision budgetDecision = runBudget.evaluate(total, modelCalls);
                if (budgetDecision.exceeded()) {
                    Map<String, Object> data = eventPayload(null, null, null, null);
                    data.put("step", steps);
                    data.putAll(runBudget.eventFields(budgetDecision));
                    emitEvent(run, "run_budget_exceeded", data);
                    throw new RuntimePolicy.RuntimePolicyError("Run budget exceeded by " + budgetDecision.reason, "run_budget");
                }
                if (budgetDecision.shouldWarn() && !budgetWarningEmitted) {
                    budgetWarningEmitted = true;
                    Map<String, Object> data = eventPayload(null, null, null, null);
                    data.put("step", steps);
                    data.putAll(runBudget.eventFields(budgetDecision));
                    emitEvent(run, "run_budget_warning", data);
                }
                boolean forceFinal = budgetDecision.shouldFinalize();
                if (forceFinal) {
                    Map<String, Object> data = eventPayload(null, null, null, null);
                    data.put("step", steps);
                    data.putAll(runBudget.eventFields(budgetDecision));
                    emitEvent(run, "run_budget_finalizing", data);
                }
                List<List<Map<String, Object>>> toolDefs = tools.toolDefinitions(mode);
                List<Map<String, Object>> baseTools = new ArrayList<>(toolDefs.get(0));
                List<Map<String, Object>> extraTools = new ArrayList<>(toolDefs.get(1));
                if (forceFinal) {
                    baseTools = new ArrayList<>();
                    extraTools = new ArrayList<>();
                }
                ContextManager.TokenEstimator estimator = contextManager.estimator;
                int toolSchemaTokens = (baseTools.isEmpty() && extraTools.isEmpty()) ? 0
                        : estimator.countText(Json.dumps(concat(baseTools, extraTools)));
                Map<String, Object> finalInstruction = mapOf("role", "system",
                        "content", "The run budget is closing. Return the best truthful final answer now. "
                                + "Do not call tools. State incomplete work explicitly.");
                String provider = modelConfig.get("provider") != null ? String.valueOf(modelConfig.get("provider")) : settings.getProvider();
                String modelName = modelConfig.get("model") != null ? String.valueOf(modelConfig.get("model")) : settings.getModel();
                ContextManager.ContextDecision stepContext = contextManager.prepareStep(modelMessages, provider, modelName,
                        toolSchemaTokens + (forceFinal ? estimator.countMessage(finalInstruction) : 0),
                        (source, previous) -> summarizeContext(source, previous, run));
                modelMessages = new ArrayList<>(stepContext.messages);
                List<Map<String, Object>> requestMessages = new ArrayList<>(modelMessages);
                if (forceFinal) requestMessages.add(finalInstruction);
                int systemTokens = 0, toolTokens = 0, historyTokens = 8;
                for (Map<String, Object> item : requestMessages) {
                    String role = str(item.get("role"));
                    int c = estimator.countMessage(item);
                    if ("system".equals(role)) systemTokens += c;
                    else if ("tool".equals(role)) toolTokens += c;
                    else historyTokens += c;
                }
                int preparedTokens = systemTokens + toolTokens + historyTokens + toolSchemaTokens;
                ContextManager.ContextDecision initialContext = stepContext;
                Map<String, Object> contextInfo = new LinkedHashMap<>();
                contextInfo.put("estimated_tokens", preparedTokens);
                contextInfo.put("original_estimated_tokens", initialContext.originalEstimatedTokens != null
                        ? initialContext.originalEstimatedTokens + toolSchemaTokens : preparedTokens);
                contextInfo.put("prepared_input_tokens", preparedTokens);
                contextInfo.put("context_window", stepContext.contextWindow);
                contextInfo.put("max_input_tokens", stepContext.maxInputTokens);
                contextInfo.put("working_input_budget", stepContext.workingInputBudget);
                contextInfo.put("tool_result_budget_tokens", stepContext.toolResultBudgetTokens);
                contextInfo.put("tool_schema_tokens_estimated", toolSchemaTokens);
                Map<String, Object> breakdown = new LinkedHashMap<>();
                breakdown.put("system", systemTokens);
                breakdown.put("messages", historyTokens);
                breakdown.put("tool_results", toolTokens);
                breakdown.put("tool_schemas", toolSchemaTokens);
                contextInfo.put("breakdown", breakdown);
                contextInfo.put("tool_result_tokens_before", initialContext.originalToolResultTokens != null
                        ? initialContext.originalToolResultTokens : toolTokens);
                contextInfo.put("tool_result_tokens_after", initialContext.preparedToolResultTokens != null
                        ? initialContext.preparedToolResultTokens : toolTokens);
                boolean initialCompacted = initialContext.compacted || (steps == startStep && contextDecision != null && contextDecision.compacted);
                contextInfo.put("compacted", initialCompacted);
                contextInfo.put("compaction_stage", initialContext.compacted ? initialContext.compactionStage
                        : (steps == startStep && contextDecision != null ? contextDecision.compactionStage : "none"));
                contextInfo.put("summary_validated", initialContext.summaryValidated);
                contextInfo.put("summary_updated", initialContext.summaryUpdated);
                contextInfo.put("dropped_messages", initialContext.droppedMessages);
                Map<String, Object> preparedData = eventPayload(null, null, null, null);
                preparedData.put("step", steps);
                preparedData.put("provider", provider);
                preparedData.put("model", modelName);
                preparedData.put("context", contextInfo);
                emitEvent(run, "context_prepared", preparedData);
                // Save the input boundary before calling the model. An interrupted
                // run can then replay from this step without losing its context.
                Map<String, Object> checkpointState = new LinkedHashMap<>();
                checkpointState.put("model_messages", modelMessages);
                checkpointState.put("usage", total);
                checkpointState.put("next_step", steps);
                checkpointState.put("plan_task_id", planTaskId);
                List<String> activated = new ArrayList<>(tools.activatedTools);
                activated.sort(String::compareTo);
                checkpointState.put("activated_tools", activated);
                checkpointState.put("model_calls", modelCalls);
                checkpoints.save(runId, conversationId, steps, checkpointState);
                Map<String, Object> request = new LinkedHashMap<>();
                request.put("messages", requestMessages);
                request.put("tools", concat(baseTools, extraTools));
                request.put("provider", provider);
                request.put("model", modelName);
                Map<String, Object> requestData = new LinkedHashMap<>();
                requestData.put("step", steps);
                requestData.put("request", request);
                requestData.put("request_sha256", RuntimePolicy.sha256Hex(Json.dumps(request)));
                emitEvent(run, "model_request", requestData);
                final int currentStep = steps;
                ModelClient.DeltaSink onTextDelta = delta -> broadcast("agent.event", mapOf(
                        "event_id", Util.uid(), "run_id", runId, "conversation_id", conversationId,
                        "type", "assistant_delta", "step", currentStep, "delta", delta, "event_time", Util.now()));
                ModelClient.DeltaSink onReasoningDelta = delta -> broadcast("agent.event", mapOf(
                        "event_id", Util.uid(), "run_id", runId, "conversation_id", conversationId,
                        "type", "reasoning_delta", "step", currentStep, "delta", delta, "event_time", Util.now()));
                ModelClient.ModelReply reply = model.complete(requestMessages, extraTools, baseTools, onTextDelta, onReasoningDelta);
                modelCalls += 1;
                for (String key : new ArrayList<>(total.keySet())) {
                    total.put(key, RuntimePolicy.intVal(total.get(key)) + RuntimePolicy.intVal(reply.usage.get(key)));
                }
                RuntimePolicy.BudgetDecision afterCallBudget = runBudget.evaluate(total, modelCalls);
                if (afterCallBudget.exceeded()) {
                    Map<String, Object> data = eventPayload(null, null, null, reply.usage);
                    data.put("step", steps);
                    data.putAll(runBudget.eventFields(afterCallBudget));
                    emitEvent(run, "run_budget_exceeded", data);
                    throw new RuntimePolicy.RuntimePolicyError("Run budget exceeded by " + afterCallBudget.reason, "run_budget");
                }
                Map<String, Object> assistant = new LinkedHashMap<>();
                assistant.put("role", "assistant");
                assistant.put("content", reply.content);
                assistant.put("reasoning", reply.reasoning);
                assistant.put("tool_calls", reply.toolCalls);
                addMessage(conversationId, assistant);
                Map<String, Object> assistantData = eventPayload(assistant, null, null, reply.usage);
                assistantData.put("step", steps);
                assistantData.put("provider", provider);
                assistantData.put("model", modelName);
                emitEvent(run, "assistant_message", assistantData);
                Map<String, Object> assistantMessage = new LinkedHashMap<>();
                assistantMessage.put("role", "assistant");
                assistantMessage.put("content", reply.content == null ? "" : reply.content);
                if (!reply.toolCalls.isEmpty()) {
                    List<Map<String, Object>> callDefs = new ArrayList<>();
                    for (Map<String, Object> c : reply.toolCalls) {
                        Map<String, Object> fn = new LinkedHashMap<>();
                        fn.put("name", c.get("name"));
                        fn.put("arguments", Json.dumps(c.get("arguments")));
                        Map<String, Object> def = new LinkedHashMap<>();
                        def.put("id", c.get("id"));
                        def.put("type", "function");
                        def.put("function", fn);
                        callDefs.add(def);
                    }
                    assistantMessage.put("tool_calls", callDefs);
                }
                modelMessages.add(assistantMessage);
                if (reply.toolCalls.isEmpty()) {
                    finalContent = reply.content == null ? "" : reply.content;
                    completedLoop = true;
                    break;
                }
                if (forceFinal) {
                    throw new RuntimePolicy.RuntimePolicyError(
                            "Model attempted a tool call while the run budget was finalizing", "run_budget");
                }
                repeatedCalls.observe(reply.toolCalls);
                // 工具结果按调用顺序写入会话，保证下一轮模型输入能匹配各自的 tool_call_id。
                for (Map<String, Object> call : reply.toolCalls) {
                    Map<String, Object> callData = new LinkedHashMap<>();
                    callData.put("step", steps);
                    callData.put("tool_call", call);
                    emitEvent(run, "tool_call", callData);
                    long started = System.nanoTime();
                    String output;
                    boolean success;
                    String error;
                    try {
                        output = tools.execute(runId, str(call.get("name")), Json.toMap(call.get("arguments")),
                                str(call.get("id")), mode);
                        success = true;
                        error = null;
                    } catch (McpManager.McpToolError exc) {
                        output = exc.payload();
                        success = false;
                        error = exc.getMessage();
                    } catch (Exception exc) {
                        output = "";
                        success = false;
                        error = exc.getMessage() == null ? exc.getClass().getSimpleName() : exc.getMessage();
                    }
                    // Repeated computer failures and unchanged observations stop
                    // the run before another ineffective action is attempted.
                    computerGuard.record(runId, str(call.get("name")), success, output, error);
                    long durationMs = (System.nanoTime() - started) / 1_000_000L;
                    readSkill |= success && "skill_read".equals(call.get("name"));
                    if (success && "task_create".equals(call.get("name"))) {
                        try {
                            Map<String, Object> taskPayload = Json.toMap(Json.loads(output, null));
                            Map<String, Object> task = Json.toMap(taskPayload.get("task"));
                            if (task.get("id") != null) planTaskId = String.valueOf(task.get("id"));
                        } catch (Exception ignored) {
                        }
                    }
                    Map<String, Object> toolMessage = new LinkedHashMap<>();
                    toolMessage.put("role", "tool");
                    toolMessage.put("content", (output == null || output.isEmpty())
                            ? (error == null ? "" : error) : output);
                    toolMessage.put("name", call.get("name"));
                    toolMessage.put("tool_call_id", call.get("id"));
                    addMessage(conversationId, toolMessage);
                    modelMessages.add(toolMessage);
                    Map<String, Object> toolResult = new LinkedHashMap<>();
                    toolResult.put("tool_call_id", call.get("id"));
                    toolResult.put("tool_name", call.get("name"));
                    if (success && "skill_read".equals(call.get("name"))) {
                        try {
                            Map<String, Object> parsed = Json.toMap(Json.loads(output, null));
                            if (parsed.get("skill_ref") != null) toolResult.put("skill_ref", parsed.get("skill_ref"));
                        } catch (Exception ignored) {
                        }
                    }
                    toolResult.put("success", success);
                    toolResult.put("output", output);
                    toolResult.put("error", error);
                    toolResult.put("duration_ms", durationMs);
                    Map<String, Object> resultData = new LinkedHashMap<>();
                    resultData.put("step", steps);
                    resultData.put("tool_result", toolResult);
                    emitEvent(run, "tool_result", resultData);
                    Map<String, Object> evidenceData = new LinkedHashMap<>();
                    evidenceData.put("tool_call_id", call.get("id"));
                    evidenceData.put("tool_name", call.get("name"));
                    evidenceData.put("arguments", call.get("arguments"));
                    evidenceData.put("success", success);
                    evidenceData.put("output", output);
                    evidenceData.put("error", error);
                    evidenceData.put("duration_ms", durationMs);
                    evidenceData.put("task_id", planTaskId);
                    evidenceData.put("task_step", steps);
                    evidence.record(runId, "tool_result", evidenceData);
                }
                Map<String, Object> nextState = new LinkedHashMap<>();
                nextState.put("model_messages", modelMessages);
                nextState.put("usage", total);
                nextState.put("next_step", steps + 1);
                nextState.put("plan_task_id", planTaskId);
                List<String> activatedNow = new ArrayList<>(tools.activatedTools);
                activatedNow.sort(String::compareTo);
                nextState.put("activated_tools", activatedNow);
                nextState.put("model_calls", modelCalls);
                checkpoints.save(runId, conversationId, steps, nextState);
            }
            if (!completedLoop) {
                throw new RuntimePolicy.RuntimePolicyError("Maximum step limit (" + settings.getMaxSteps() + ") reached", "max_steps");
            }
            run.put("status", "completed");
            run.put("updated_at", Util.now());
            run.put("completed_at", Util.now());
            run.put("stop_reason", "completed");
            saveRun(run);
            Map<String, Object> finalMessage = new LinkedHashMap<>();
            finalMessage.put("role", "assistant");
            finalMessage.put("content", finalContent);
            finalMessage.put("reasoning", null);
            finalMessage.put("tool_calls", new ArrayList<>());
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("run_id", runId);
            result.put("final_message", finalMessage);
            result.put("messages", new ArrayList<>());
            result.put("steps", steps);
            result.put("stop_reason", "completed");
            result.put("usage", total);
            result.put("error", null);
            result.put("plan_task_id", planTaskId);
            if ("plan".equals(mode) && (planTaskId == null || planTaskId.isEmpty())) {
                Map<String, Object> task = createPlanTask(run, finalContent);
                planTaskId = String.valueOf(task.get("id"));
                result.put("plan_task_id", planTaskId);
                finalMessage.put("content", finalContent + "\n\n计划已保存，等待你确认后执行。");
            }
            Map<String, Object> completedData = eventPayload(finalMessage, null, null, total);
            completedData.put("result", result);
            completedData.put("stop_reason", "completed");
            emitEvent(run, "agent_completed", completedData);
            if (trialModel == null) {
                Map<String, Object> runSnapshot = new LinkedHashMap<>(run);
                Map<String, Object> resultSnapshot = new LinkedHashMap<>(result);
                trackBackground(() -> postRun(runSnapshot, resultSnapshot));
            }
            return result;
        } catch (RuntimePolicy.RuntimePolicyError exc) {
            run.put("status", "failed");
            run.put("updated_at", Util.now());
            run.put("completed_at", Util.now());
            run.put("error", exc.getMessage());
            run.put("stop_reason", exc.stopReason());
            saveRun(run);
            Map<String, Object> failData = eventPayload(null, null, null, null);
            failData.put("error", mapOf("type", "RuntimePolicyError", "message", exc.getMessage()));
            emitEvent(run, "agent_failed", failData);
            throw new RpcFault(-32603, "Agent run failed", mapOf("run_id", runId, "message", exc.getMessage()));
        } catch (RpcFault exc) {
            if (!"failed".equals(run.get("status"))) {
                run.put("status", "failed");
                run.put("updated_at", Util.now());
                run.put("completed_at", Util.now());
                run.put("error", exc.rpcMessage());
                run.put("stop_reason", "error");
                saveRun(run);
                Map<String, Object> failData = eventPayload(null, null, null, null);
                failData.put("error", mapOf("type", "RpcFault", "message", exc.rpcMessage()));
                emitEvent(run, "agent_failed", failData);
            }
            throw exc;
        } catch (Exception exc) {
            run.put("status", "failed");
            run.put("updated_at", Util.now());
            run.put("completed_at", Util.now());
            run.put("error", exc.getMessage());
            run.put("stop_reason", "error");
            saveRun(run);
            Map<String, Object> failData = eventPayload(null, null, null, null);
            failData.put("error", mapOf("type", exc.getClass().getSimpleName(), "message", exc.getMessage()));
            emitEvent(run, "agent_failed", failData);
            throw new RpcFault(-32603, "Agent run failed", mapOf("run_id", runId, "message", exc.getMessage()));
        } finally {
            if (readSkill && trialModel == null && !"plan".equals(mode)
                    && List.of("completed", "failed").contains(String.valueOf(run.get("status")))) {
                trackBackground(() -> rsi.afterRun(runId));
            }
            computerGuard.clear(runId);
            computer.endRun(runId);
        }
    }

    private static List<Map<String, Object>> concat(List<Map<String, Object>> a, List<Map<String, Object>> b) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (a != null) out.addAll(a);
        if (b != null) out.addAll(b);
        return out;
    }

    private Map<String, Object> eventPayload(Object message, Object toolCall, Object toolResult, Object usage) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("message", message);
        data.put("tool_call", toolCall);
        data.put("tool_result", toolResult);
        data.put("usage", usage);
        return data;
    }

    private List<Map<String, Object>> conversationMessages(String cid) {
        try {
            List<Row> msgs = db.fetchAll("SELECT * FROM messages WHERE conversation_id=? ORDER BY id", cid);
            List<Map<String, Object>> messages = new ArrayList<>();
            for (Row m : msgs) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("role", m.str("role"));
                item.put("content", m.get("content"));
                item.put("name", m.get("name"));
                item.put("tool_call_id", m.get("tool_call_id"));
                com.fasterxml.jackson.databind.JsonNode calls = Json.loads(m.str("tool_calls_json"), Json.arr());
                item.put("tool_calls", calls == null || calls.isNull() ? new ArrayList<>() : Json.toJava(calls));
                item.put("reasoning", m.get("reasoning"));
                messages.add(item);
            }
            return messages;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<Map<String, Object>> historyForModel(List<Map<String, Object>> history) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> message : history) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("role", message.get("role"));
            item.put("content", message.get("content") == null ? "" : message.get("content"));
            if (message.get("tool_calls") instanceof List<?> calls && !calls.isEmpty()) {
                List<Map<String, Object>> defs = new ArrayList<>();
                for (Object c : calls) {
                    if (!(c instanceof Map<?, ?> cm)) continue;
                    Map<String, Object> fn = new LinkedHashMap<>();
                    fn.put("name", cm.get("name"));
                    fn.put("arguments", Json.dumps(cm.get("arguments")));
                    Map<String, Object> def = new LinkedHashMap<>();
                    def.put("id", cm.get("id"));
                    def.put("type", "function");
                    def.put("function", fn);
                    defs.add(def);
                }
                item.put("tool_calls", defs);
            }
            if (message.get("tool_call_id") != null && !String.valueOf(message.get("tool_call_id")).isEmpty()) {
                item.put("tool_call_id", message.get("tool_call_id"));
            }
            if (message.get("name") != null && !String.valueOf(message.get("name")).isEmpty()) {
                item.put("name", message.get("name"));
            }
            result.add(item);
        }
        return result;
    }

    private static String systemPrompt(String mode) {
        String common = "You are Ovi-Agent, a reliable local AI agent. Work toward the user's actual result, use tools when useful, "
                + "keep durable task state current, publish deliverables, and never claim an action succeeded without evidence. "
                + "Use tool_catalog to discover and activate optional capabilities before calling them.";
        if ("plan".equals(mode)) {
            return common + " You are in PLAN MODE. Inspect and research only. Do not perform side effects. "
                    + "Create exactly one pending Task with task_create, including concrete ordered steps, constraints, and success criteria.";
        }
        return common;
    }

    private static String skillCatalog(List<Map<String, Object>> skills) {
        List<Map<String, Object>> sorted = new ArrayList<>(skills);
        sorted.sort((a, b) -> Boolean.compare(!"project".equals(a.get("scope")), !"project".equals(b.get("scope"))));
        Map<String, Map<String, Object>> selected = new LinkedHashMap<>();
        for (Map<String, Object> skill : sorted) {
            if (Boolean.TRUE.equals(skill.get("enabled"))) {
                selected.putIfAbsent(String.valueOf(skill.get("name")), skill);
            }
        }
        List<String> lines = new ArrayList<>();
        for (Map<String, Object> skill : selected.values()) {
            lines.add("- " + skill.get("name") + " (" + skill.getOrDefault("scope", "project") + "): " + str(skill.get("description")));
        }
        return clip(String.join("\n", lines), 6000);
    }

    private String summarizeContext(String source, String previous, Map<String, Object> run) {
        Map<String, Object> config = roleModelConfig("summary");
        if (config == null) return (previous == null ? "" : previous) + "\n" + tail(source, 12000);
        String prompt = "Create a compact factual rolling summary for continuing this conversation. Preserve user goals, constraints, "
                + "decisions, unresolved issues, file paths, tool outcomes and next steps. Do not add facts.\n\n"
                + "PREVIOUS SUMMARY:\n" + (previous == null || previous.isEmpty() ? "(none)" : previous) + "\n\nNEW HISTORY:\n" + source;
        try {
            ModelClient.ModelReply reply = new ModelClient(settings, config)
                    .complete(List.of(mapOf("role", "user", "content", prompt)), new ArrayList<>(), new ArrayList<>());
            if (run != null) recordAuxiliaryUsage(run, "context_summary", reply.usage, config);
            return reply.content == null || reply.content.isEmpty() ? tail(source, 12000) : reply.content;
        } catch (Exception e) {
            return previous == null ? "" : previous;
        }
    }

    private void recordAuxiliaryUsage(Map<String, Object> run, String role, Map<String, Object> usage, Map<String, Object> config) {
        Map<String, Object> data = eventPayload(null, null, null, usage);
        data.put("role", role);
        data.put("provider", config.get("provider") == null ? settings.getProvider() : config.get("provider"));
        data.put("model", config.get("model") == null ? settings.getModel() : config.get("model"));
        emitEvent(run, "auxiliary_model_completed", data);
    }

    @Override
    public void trackBackground(Runnable task) {
        Future<?> future = backgroundExecutor.submit(task);
        backgroundTasks.add(future);
    }

    @SuppressWarnings("unchecked")
    private void postRun(Map<String, Object> run, Map<String, Object> result) {
        try {
            emitEvent(run, "post_run_started", eventPayload(null, null, null, null));
            Map<String, Object> config = roleModelConfig("reflection");
            List<Map<String, Object>> memories = new ArrayList<>();
            Map<String, Object> finalMessage = Json.toMap(result.get("final_message"));
            String assistantContent = finalMessage.get("content") == null ? null : String.valueOf(finalMessage.get("content"));
            if (config != null && assistantContent != null && !assistantContent.isEmpty()
                    && MemoryService.shouldReflect(str(run.get("user_message")), assistantContent)) {
                MemoryService.ReflectionModel reflectModel = prompt -> {
                    ModelClient.ModelReply reply = new ModelClient(settings, config)
                            .complete(List.of(mapOf("role", "user", "content", prompt)), new ArrayList<>(), new ArrayList<>());
                    recordAuxiliaryUsage(run, "memory_reflection", reply.usage, config);
                    return reply.content == null ? "{}" : reply.content;
                };
                memories = memoryService.reflect(str(run.get("user_message")), assistantContent, reflectModel, String.valueOf(run.get("id")));
            }
            Map<String, Object> maintenanceConfig = roleModelConfig("maintenance");
            MemoryService.ReflectionModel maintenanceModel = null;
            if (maintenanceConfig != null) {
                maintenanceModel = prompt -> {
                    ModelClient.ModelReply reply = new ModelClient(settings, maintenanceConfig)
                            .complete(List.of(mapOf("role", "user", "content", prompt)), new ArrayList<>(), new ArrayList<>());
                    recordAuxiliaryUsage(run, "memory_maintenance", reply.usage, maintenanceConfig);
                    return reply.content == null ? "{}" : reply.content;
                };
            }
            memoryService.maintain(maintenanceModel);
            Map<String, Object> distillConfig = roleModelConfig("skill_learning");
            SkillLearningService.DistillationModel distillModel = null;
            if (distillConfig != null) {
                distillModel = prompt -> {
                    ModelClient.ModelReply reply = new ModelClient(settings, distillConfig)
                            .complete(List.of(mapOf("role", "user", "content", prompt)), new ArrayList<>(), new ArrayList<>());
                    recordAuxiliaryUsage(run, "skill_learning", reply.usage, distillConfig);
                    return reply.content == null ? "{}" : reply.content;
                };
            }
            Map<String, Object> candidate = skillLearning.learn(run, distillModel, skills());
            List<String> memoryIds = new ArrayList<>();
            for (Map<String, Object> m : memories) memoryIds.add(String.valueOf(m.get("id")));
            Map<String, Object> postRunInfo = new LinkedHashMap<>();
            postRunInfo.put("memories_created_or_updated", memoryIds);
            postRunInfo.put("skill_candidate", candidate);
            Map<String, Object> data = eventPayload(null, null, null, null);
            data.put("post_run", postRunInfo);
            emitEvent(run, "post_run_completed", data);
        } catch (Exception exc) {
            Map<String, Object> data = eventPayload(null, null, null, null);
            data.put("error", mapOf("type", exc.getClass().getSimpleName(), "message", exc.getMessage()));
            try {
                emitEvent(run, "post_run_failed", data);
            } catch (Exception ignored) {
            }
        }
    }

    private Map<String, Object> createPlanTask(Map<String, Object> run, String content) {
        List<Map<String, Object>> steps = new ArrayList<>();
        for (String line : content.split("\n")) {
            String clean = line.strip();
            if (clean.startsWith("- ") || clean.startsWith("* ")) {
                steps.add(mapOf("title", clean.substring(2).strip()));
            } else if (clean.length() > 3 && Character.isDigit(clean.charAt(0))
                    && (clean.startsWith(". ", 1) || clean.startsWith("、", 1))) {
                steps.add(mapOf("title", clean.substring(3).strip()));
            }
        }
        if (steps.isEmpty()) steps.add(mapOf("title", "按已确认的计划完成目标", "description", clip(content, 4000)));
        if (steps.size() > 30) steps = new ArrayList<>(steps.subList(0, 30));
        String userMessage = str(run.get("user_message"));
        return taskService.create(clip(userMessage, 80), userMessage, content, steps, List.of(), List.of(),
                run.get("conversation_id") == null ? null : String.valueOf(run.get("conversation_id")),
                String.valueOf(run.get("id")), "pending");
    }

    // ================================================================ runs / trace

    private Map<String, Object> runGet(Map<String, Object> params) {
        String rid = requiredStr(params, "run_id");
        try {
            Row row = db.fetchOne("SELECT * FROM runs WHERE id=?", rid);
            if (row == null) throw new RpcFault(-32000, "Run not found");
            return mapOf("run", Json.toMap(row));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> runList(Map<String, Object> params) {
        List<String> clauses = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        if (params.get("conversation_id") != null && !String.valueOf(params.get("conversation_id")).isEmpty()) {
            clauses.add("conversation_id=?");
            values.add(params.get("conversation_id"));
        }
        if (params.get("status") != null && !String.valueOf(params.get("status")).isEmpty()) {
            clauses.add("status=?");
            values.add(params.get("status"));
        }
        String where = clauses.isEmpty() ? "" : " WHERE " + String.join(" AND ", clauses);
        values.add(Math.max(1, Math.min(intParam(params, "limit", 100), 500)));
        try {
            List<Row> rows = db.fetchAll("SELECT * FROM runs" + where + " ORDER BY created_at DESC LIMIT ?", values.toArray());
            List<Map<String, Object>> runs = new ArrayList<>();
            for (Row r : rows) runs.add(Json.toMap(r));
            return mapOf("runs", runs);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> runCancel(Map<String, Object> params) {
        String rid = requiredStr(params, "run_id");
        CompletableFuture<Map<String, Object>> future = running.get(rid);
        if (future != null && !future.isDone()) {
            future.cancel(true);
            try {
                future.get(5, TimeUnit.SECONDS);
            } catch (Exception ignored) {
            }
            // 被取消的 Run 需要把状态落库
            try {
                Row row = db.fetchOne("SELECT status FROM runs WHERE id=?", rid);
                if (row != null && List.of("pending", "running").contains(row.str("status"))) {
                    db.execute("UPDATE runs SET status='cancelled',updated_at=?,completed_at=?,stop_reason='cancelled' WHERE id=?",
                            Util.now(), Util.now(), rid);
                    broadcast("run.status", mapOf("run_id", rid, "status", "cancelled"));
                }
            } catch (SQLException ignored) {
            }
            cancelRunApprovals(rid);
        }
        return runGet(mapOf("run_id", rid));
    }

    /** 取消该 Run 仍处于 pending 的审批，避免界面残留无法处理的审批卡片。 */
    private void cancelRunApprovals(String runId) {
        try {
            List<Row> rows = db.fetchAll("SELECT data_json FROM approvals WHERE status='pending'");
            for (Row row : rows) {
                Map<String, Object> approval = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                if (runId.equals(String.valueOf(approval.get("run_id")))) {
                    cancelApproval(String.valueOf(approval.get("id")));
                }
            }
        } catch (SQLException ignored) {
        }
    }

    private Map<String, Object> runInterrupt(Map<String, Object> params) {
        Map<String, Object> result = runCancel(params);
        Map<String, Object> run = Json.toMap(result.get("run"));
        if ("cancelled".equals(run.get("status"))) {
            try {
                db.execute("UPDATE runs SET status='interrupted',stop_reason='interrupted' WHERE id=?", run.get("id"));
            } catch (SQLException e) {
                throw new IllegalStateException(e);
            }
        }
        return runGet(params);
    }

    private Map<String, Object> runRecover(Map<String, Object> params) {
        // 只恢复有检查点的终止 Run；新 Run 继承旧 Run 的消息和用量状态。
        Map<String, Object> old = Json.toMap(runGet(params).get("run"));
        if (!List.of("failed", "cancelled", "interrupted").contains(String.valueOf(old.get("status")))) {
            throw new RpcFault(-32001, "Run is not recoverable");
        }
        if (old.get("conversation_id") == null) {
            throw new RpcFault(-32001, "Run conversation was deleted; recovery is unavailable");
        }
        Map<String, Object> checkpoint = checkpoints.get(String.valueOf(old.get("id")));
        if (checkpoint == null) throw new RpcFault(-32001, "Run has no recoverable checkpoint");
        Map<String, Object> run = newRun(old.get("conversation_id") == null ? null : String.valueOf(old.get("conversation_id")),
                str(old.get("user_message")), str(old.getOrDefault("mode", "normal")),
                String.valueOf(old.get("id")), null, null, null, null);
        checkpoints.cloneForRecovery(String.valueOf(old.get("id")), String.valueOf(run.get("id")));
        Map<String, Object> state = Json.toMap(checkpoint.get("state"));
        Map<String, Object> result = executeRunAsync(run, state, null, null);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("recovered_from_run_id", old.get("id"));
        out.put("run", run);
        out.put("result", result);
        return out;
    }

    private Map<String, Object> traceGet(Map<String, Object> params) {
        Map<String, Object> run = Json.toMap(runGet(params).get("run"));
        List<Map<String, Object>> events = new ArrayList<>();
        try {
            List<Row> rows = db.fetchAll("SELECT data_json FROM events WHERE run_id=? ORDER BY sequence", run.get("id"));
            for (Row r : rows) events.add(Json.toMap(Json.loads(r.str("data_json", "{}"), null)));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        Map<String, Object> usageSummary = RunInsights.summarizeRunUsage(events, runBudget);
        Map<String, Object> usage = Json.toMap(usageSummary.get("main_agent"));
        Map<String, Object> modelEvent = null;
        for (Map<String, Object> e : events) {
            if (List.of("assistant_message", "context_prepared").contains(String.valueOf(e.get("type")))) {
                modelEvent = e;
                break;
            }
        }
        int maxStep = 0;
        for (Map<String, Object> e : events) maxStep = Math.max(maxStep, RuntimePolicy.intVal(e.get("step")));
        Map<String, Object> trace = new LinkedHashMap<>();
        trace.put("run_id", run.get("id"));
        trace.put("conversation_id", run.get("conversation_id"));
        trace.put("status", run.get("status"));
        trace.put("started_at", run.get("started_at") != null ? run.get("started_at") : run.get("created_at"));
        trace.put("completed_at", run.get("completed_at"));
        trace.put("provider", modelEvent == null ? settings.getProvider() : modelEvent.get("provider"));
        trace.put("model", modelEvent == null ? settings.getModel() : modelEvent.get("model"));
        trace.put("steps", maxStep);
        trace.put("stop_reason", run.get("stop_reason"));
        trace.put("input_tokens", usage.get("input_tokens"));
        trace.put("output_tokens", usage.get("output_tokens"));
        trace.put("total_tokens", usage.get("total_tokens"));
        trace.put("event_count", events.size());
        boolean includeRequests = Boolean.TRUE.equals(params.get("include_model_requests"));
        List<Map<String, Object>> visible = new ArrayList<>();
        for (Map<String, Object> event : events) {
            if (!includeRequests && "model_request".equals(event.get("type"))) {
                Map<String, Object> copy = new LinkedHashMap<>(event);
                copy.remove("request");
                visible.add(copy);
            } else {
                visible.add(event);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("trace", trace);
        out.put("events", visible);
        out.put("usage_summary", usageSummary);
        return out;
    }

    // ================================================================ approvals

    private boolean requestApproval(String runId, String callId, Map<String, Object> arguments, String reason) {
        String stamp = Util.now(), aid = Util.uid();
        String toolName = arguments.get("tool_name") != null ? String.valueOf(arguments.get("tool_name"))
                : (reason.startsWith("执行电脑操作") ? "computer" : "tool");
        if (settings.isBenchmarkContainer()) {
            return Set.of("shell", "write_file").contains(toolName);
        }
        String conversationId = null;
        try {
            conversationId = Json.toMap(runGet(mapOf("run_id", runId)).get("run")).get("conversation_id") == null
                    ? null : String.valueOf(Json.toMap(runGet(mapOf("run_id", runId)).get("run")).get("conversation_id"));
        } catch (RpcFault ignored) {
        }
        PermissionRules.PermissionVerdict verdict = permissionRules.evaluate(toolName, conversationId, runId, arguments);
        if ("allow".equals(verdict.effect)) return true;
        if ("deny".equals(verdict.effect)) return false;
        Map<String, Object> approval = new LinkedHashMap<>();
        approval.put("id", aid);
        approval.put("run_id", runId);
        approval.put("conversation_id", conversationId);
        approval.put("tool_name", toolName);
        approval.put("tool_call_id", callId);
        approval.put("arguments", arguments);
        approval.put("reason", reason);
        approval.put("ui_scope", toolName.startsWith("computer") ? "desktop" : "sandbox");
        approval.put("status", "pending");
        approval.put("created_at", stamp);
        approval.put("resolved_at", null);
        approval.put("matched_rule_id", null);
        approval.put("available_scopes", permissionRules.signingKey() != null
                ? List.of("once", "run", "conversation", "global") : List.of("once"));
        try {
            db.execute("INSERT INTO approvals VALUES(?,?,?,?)", aid, Json.dumps(approval), "pending", stamp);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        CompletableFuture<Boolean> future = new CompletableFuture<>();
        approvalWaiters.put(aid, future);
        broadcast("approval.required", approval);
        try {
            Map<String, Object> runRecord = Json.toMap(runGet(mapOf("run_id", runId)).get("run"));
            Map<String, Object> data = eventPayload(null, null, null, null);
            data.put("approval_id", aid);
            data.put("tool_name", toolName);
            emitEvent(runRecord, "approval_requested", data);
        } catch (RpcFault ignored) {
        }
        try {
            return future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException e) {
            return false;
        } finally {
            approvalWaiters.remove(aid);
        }
    }

    private void cancelApproval(String approvalId) {
        Map<String, Object> approval;
        try {
            approval = Json.toMap(approvalGet(mapOf("approval_id", approvalId)).get("approval"));
        } catch (RpcFault e) {
            return;
        }
        if (!"pending".equals(approval.get("status"))) return;
        approval.put("status", "cancelled");
        approval.put("resolved_at", Util.now());
        try {
            db.execute("UPDATE approvals SET data_json=?,status=? WHERE id=?", Json.dumps(approval), "cancelled", approvalId);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        broadcast("approval.resolved", approval);
    }

    private Map<String, Object> approvalList(Map<String, Object> params) {
        String status = params.get("status") == null ? null : String.valueOf(params.get("status"));
        int limit = intParam(params, "limit", 50);
        try {
            List<Row> rows = status != null && !status.isEmpty()
                    ? db.fetchAll("SELECT data_json FROM approvals WHERE status=? ORDER BY created_at DESC LIMIT ?", status, limit)
                    : db.fetchAll("SELECT data_json FROM approvals ORDER BY created_at DESC LIMIT ?", limit);
            List<Map<String, Object>> approvals = new ArrayList<>();
            for (Row r : rows) approvals.add(Json.toMap(Json.loads(r.str("data_json", "{}"), null)));
            return mapOf("approvals", approvals);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> approvalGet(Map<String, Object> params) {
        String aid = requiredStr(params, "approval_id");
        try {
            Row row = db.fetchOne("SELECT data_json FROM approvals WHERE id=?", aid);
            if (row == null) throw new RpcFault(-32000, "Approval not found");
            return mapOf("approval", Json.toMap(Json.loads(row.str("data_json", "{}"), null)));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> resolveApproval(String aid, boolean decision, String scope) {
        Map<String, Object> approval = Json.toMap(approvalGet(mapOf("approval_id", aid)).get("approval"));
        if (!"pending".equals(approval.get("status"))) throw new RpcFault(-32001, "Approval is already resolved");
        if (!Set.of("once", "run", "conversation", "global").contains(scope)) {
            throw new RpcFault(-32602, "scope must be once, run, conversation, or global");
        }
        if (!"once".equals(scope) && permissionRules.signingKey() == null) {
            throw new RpcFault(-32001, "Persistent approval rules require an OS-protected signing key");
        }
        Map<String, Object> rule = null;
        if (!"once".equals(scope)) {
            // Persistent decisions are bound to the exact tool arguments and the
            // chosen scope; an edited command must be approved separately.
            String scopeId;
            if ("run".equals(scope)) scopeId = str(approval.get("run_id"));
            else if ("conversation".equals(scope)) scopeId = str(approval.get("conversation_id"));
            else scopeId = "*";
            if (scopeId.isEmpty()) throw new RpcFault(-32602, scope + " scope is unavailable for this approval");
            rule = permissionRules.add(str(approval.getOrDefault("tool_name", "tool")), decision ? "allow" : "deny",
                    scope, scopeId, Json.toMap(approval.get("arguments")),
                    str(approval.getOrDefault("reason", "User decision")));
        }
        approval.put("status", decision ? "approved" : "denied");
        approval.put("resolved_at", Util.now());
        approval.put("resolution_scope", scope);
        approval.put("created_rule_id", rule == null ? null : rule.get("id"));
        try {
            db.execute("UPDATE approvals SET data_json=?,status=? WHERE id=?", Json.dumps(approval), approval.get("status"), aid);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        CompletableFuture<Boolean> waiter = approvalWaiters.get(aid);
        if (waiter != null && !waiter.isDone()) waiter.complete(decision);
        broadcast("approval.resolved", approval);
        if (approval.get("run_id") != null && !String.valueOf(approval.get("run_id")).isEmpty()) {
            try {
                Map<String, Object> runRecord = Json.toMap(runGet(mapOf("run_id", approval.get("run_id"))).get("run"));
                Map<String, Object> data = eventPayload(null, null, null, null);
                data.put("approval_id", aid);
                data.put("tool_name", approval.get("tool_name"));
                data.put("approval_status", approval.get("status"));
                emitEvent(runRecord, "approval_resolved", data);
            } catch (RpcFault ignored) {
            }
        }
        return mapOf("approval", approval);
    }

    // ================================================================ artifacts

    private Map<String, Object> publishArtifact(Path path, String title, String description, String runId) {
        Path resolved = path.toAbsolutePath().normalize();
        Path workspaceRoot = settings.getWorkspaceDir().toAbsolutePath().normalize();
        if (Files.exists(resolved)) {
            try {
                resolved = resolved.toRealPath();
            } catch (IOException ignored) {
            }
        }
        if (!resolved.startsWith(workspaceRoot)) {
            throw new IllegalArgumentException("Artifact path escapes the workspace");
        }
        if (!Files.isRegularFile(resolved)) throw new IllegalArgumentException("Not a file: " + resolved);
        try {
            if (Files.size(resolved) > 100L * 1024 * 1024) throw new IllegalArgumentException("Artifact exceeds the 100 MiB limit");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        String aid = Util.uid(), stamp = Util.now();
        Path managed = settings.getDataDir().resolve("artifacts").resolve(aid).resolve(resolved.getFileName().toString());
        try {
            if (managed.getParent() != null) Files.createDirectories(managed.getParent());
            Files.copy(resolved, managed, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        Map<String, Object> run = Json.toMap(runGet(mapOf("run_id", runId)).get("run"));
        String mime = null;
        try {
            mime = Files.probeContentType(resolved);
        } catch (IOException ignored) {
        }
        Map<String, Object> artifact = new LinkedHashMap<>();
        artifact.put("id", aid);
        artifact.put("kind", "file");
        artifact.put("title", title);
        artifact.put("description", description);
        artifact.put("filename", resolved.getFileName().toString());
        artifact.put("mime_type", mime);
        artifact.put("size_bytes", fileSize(managed));
        artifact.put("sha256", sha256(managed));
        artifact.put("run_id", runId);
        artifact.put("conversation_id", run.get("conversation_id"));
        artifact.put("task_id", null);
        artifact.put("source_url", null);
        artifact.put("created_at", stamp);
        artifact.put("storage_path", managed.toString());
        try {
            db.execute("INSERT INTO artifacts VALUES(?,?,?)", aid, Json.dumps(artifact), stamp);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        Map<String, Object> publicView = new LinkedHashMap<>(artifact);
        publicView.remove("storage_path");
        broadcast("artifact.created", publicView);
        return publicView;
    }

    @Override
    public Map<String, Object> publishUrlArtifact(String url, String title, String description, String runId) {
        String trimmed = url == null ? "" : url.strip();
        java.net.URI parsed;
        try {
            parsed = java.net.URI.create(trimmed);
        } catch (Exception e) {
            throw new IllegalArgumentException("Artifact URL must use http or https");
        }
        if (!Set.of("http", "https").contains(String.valueOf(parsed.getScheme()).toLowerCase(Locale.ROOT))
                || parsed.getHost() == null) {
            throw new IllegalArgumentException("Artifact URL must use http or https");
        }
        String aid = Util.uid(), stamp = Util.now();
        Map<String, Object> run = Json.toMap(runGet(mapOf("run_id", runId)).get("run"));
        Map<String, Object> artifact = new LinkedHashMap<>();
        artifact.put("id", aid);
        artifact.put("kind", "url");
        artifact.put("title", title == null || title.strip().isEmpty() ? trimmed : title.strip());
        artifact.put("description", description);
        artifact.put("filename", null);
        artifact.put("mime_type", null);
        artifact.put("size_bytes", 0);
        artifact.put("sha256", null);
        artifact.put("run_id", runId);
        artifact.put("conversation_id", run.get("conversation_id"));
        artifact.put("task_id", null);
        artifact.put("source_url", trimmed);
        artifact.put("created_at", stamp);
        artifact.put("storage_path", null);
        try {
            db.execute("INSERT INTO artifacts VALUES(?,?,?)", aid, Json.dumps(artifact), stamp);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        Map<String, Object> publicView = new LinkedHashMap<>(artifact);
        publicView.remove("storage_path");
        broadcast("artifact.created", publicView);
        return publicView;
    }

    private Map<String, Object> artifactList(Map<String, Object> params) {
        List<String> clauses = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        for (String key : List.of("run_id", "conversation_id")) {
            if (params.get(key) != null && !String.valueOf(params.get(key)).isEmpty()) {
                clauses.add("json_extract(data_json, '$." + key + "')=?");
                values.add(String.valueOf(params.get(key)));
            }
        }
        String where = clauses.isEmpty() ? "" : " WHERE " + String.join(" AND ", clauses);
        values.add(Math.max(1, Math.min(intParam(params, "limit", 50), 500)));
        try {
            List<Row> rows = db.fetchAll("SELECT data_json FROM artifacts" + where + " ORDER BY created_at DESC LIMIT ?", values.toArray());
            List<Map<String, Object>> artifacts = new ArrayList<>();
            for (Row r : rows) {
                Map<String, Object> a = Json.toMap(Json.loads(r.str("data_json", "{}"), null));
                a.remove("storage_path");
                artifacts.add(a);
            }
            return mapOf("artifacts", artifacts);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> artifactGet(Map<String, Object> params) {
        String aid = params.get("id") != null ? String.valueOf(params.get("id"))
                : (params.get("artifact_id") != null ? String.valueOf(params.get("artifact_id")) : "");
        try {
            Row row = db.fetchOne("SELECT data_json FROM artifacts WHERE id=?", aid);
            if (row == null) throw new RpcFault(-32000, "Artifact not found");
            Map<String, Object> artifact = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
            artifact.remove("storage_path");
            return mapOf("artifact", artifact);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    public Path artifactPath(String aid) {
        try {
            Row row = db.fetchOne("SELECT data_json FROM artifacts WHERE id=?", aid);
            if (row == null) return null;
            Map<String, Object> data = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
            if (data.get("storage_path") == null || String.valueOf(data.get("storage_path")).isEmpty()) return null;
            Path path = Path.of(String.valueOf(data.get("storage_path"))).toAbsolutePath().normalize();
            Path root = settings.getDataDir().resolve("artifacts").toAbsolutePath().normalize();
            if (!path.startsWith(root)) return null;
            return Files.isRegularFile(path) ? path : null;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static long fileSize(Path path) {
        try {
            return Files.size(path);
        } catch (IOException e) {
            return 0;
        }
    }

    private static String sha256(Path path) {
        try {
            return RuntimePolicy.sha256Hex(Files.readAllBytes(path));
        } catch (IOException e) {
            return "";
        }
    }

    // ================================================================ tasks / memory / wiki

    private Map<String, Object> taskList(Map<String, Object> params) {
        List<Map<String, Object>> tasks = taskService.list(Math.max(1, Math.min(intParam(params, "limit", 100), 500)),
                params.get("status") == null ? null : String.valueOf(params.get("status")),
                params.get("conversation_id") == null ? null : String.valueOf(params.get("conversation_id")));
        return mapOf("tasks", tasks, "count", tasks.size());
    }

    private Map<String, Object> taskGet(Map<String, Object> params) {
        try {
            return mapOf("task", taskService.get(requiredStr(params, "task_id")));
        } catch (TaskService.KeyNotFoundException e) {
            throw new RpcFault(-32000, "Task not found");
        }
    }

    private Map<String, Object> taskSpecRevise(Map<String, Object> params) {
        Map<String, Object> changes = new LinkedHashMap<>();
        for (String key : List.of("goal", "constraints", "success_criteria")) {
            if (params.containsKey(key)) changes.put(key, params.get(key));
        }
        try {
            return mapOf("task", taskService.reviseSpec(requiredStr(params, "task_id"), changes));
        } catch (TaskService.KeyNotFoundException e) {
            throw new RpcFault(-32000, "Task not found");
        } catch (IllegalArgumentException e) {
            throw new RpcFault(-32602, e.getMessage());
        }
    }

    private Map<String, Object> taskDecision(String taskId, boolean accepted) {
        try {
            return mapOf("task", taskService.decide(taskId, accepted));
        } catch (TaskService.KeyNotFoundException e) {
            throw new RpcFault(-32000, "Task not found");
        } catch (IllegalArgumentException e) {
            throw new RpcFault(-32001, e.getMessage());
        }
    }

    private Map<String, Object> memoryPropose(Map<String, Object> params) {
        Map<String, Object> createParams = new LinkedHashMap<>();
        createParams.put("title", requiredStr(params, "title"));
        createParams.put("summary", requiredStr(params, "summary"));
        createParams.put("content", requiredStr(params, "content"));
        createParams.put("source_ref", requiredStr(params, "source_ref"));
        createParams.put("applicability", requiredStr(params, "applicability"));
        createParams.put("source_type", "manual");
        return mapOf("memory", memoryService.create(createParams));
    }

    private Map<String, Object> memoryRevise(Map<String, Object> params) {
        Map<String, Object> changes = new LinkedHashMap<>();
        changes.put("title", requiredStr(params, "title"));
        changes.put("summary", requiredStr(params, "summary"));
        changes.put("content", requiredStr(params, "content"));
        changes.put("reason", "human_revision");
        changes.put("source_ref", requiredStr(params, "source_ref"));
        changes.put("source_type", "manual");
        try {
            return mapOf("memory", memoryService.update(requiredStr(params, "memory_id"), changes));
        } catch (MemoryService.KeyNotFoundException e) {
            throw new RpcFault(-32000, "Memory not found");
        }
    }

    private Map<String, Object> memoryApprove(Map<String, Object> params) {
        try {
            return mapOf("memory", memoryService.approve(requiredStr(params, "memory_id"), "local_user",
                    boolChecks(required(params, "checks"))));
        } catch (IllegalArgumentException e) {
            throw new RpcFault(-32602, e.getMessage());
        } catch (MemoryService.KeyNotFoundException e) {
            throw new RpcFault(-32000, "Memory not found");
        }
    }

    private Map<String, Object> memoryQuarantine(Map<String, Object> params) {
        try {
            return mapOf("memory", memoryService.quarantine(requiredStr(params, "memory_id"), requiredStr(params, "reason")));
        } catch (MemoryService.KeyNotFoundException e) {
            throw new RpcFault(-32000, "Memory not found");
        } catch (IllegalArgumentException e) {
            throw new RpcFault(-32602, e.getMessage());
        }
    }

    private Map<String, Object> memoryHistory(Map<String, Object> params) {
        try {
            return mapOf("versions", memoryService.history(requiredStr(params, "memory_id")));
        } catch (MemoryService.KeyNotFoundException e) {
            throw new RpcFault(-32000, "Memory not found");
        }
    }

    private Map<String, Object> wikiList(Map<String, Object> params) {
        return mapOf("entries", wikiService.list(params.get("status") == null ? null : String.valueOf(params.get("status")), 100));
    }

    private Map<String, Object> wikiGet(Map<String, Object> params) {
        try {
            return mapOf("entry", wikiService.get(requiredStr(params, "entry_id")));
        } catch (WikiService.KeyNotFoundException e) {
            throw new RpcFault(-32000, "Wiki entry not found");
        }
    }

    private Map<String, Object> wikiPropose(Map<String, Object> params) {
        Map<String, Object> proposeParams = new LinkedHashMap<>();
        proposeParams.put("title", requiredStr(params, "title"));
        proposeParams.put("summary", requiredStr(params, "summary"));
        proposeParams.put("content", requiredStr(params, "content"));
        proposeParams.put("source_type", requiredStr(params, "source_type"));
        proposeParams.put("source_ref", requiredStr(params, "source_ref"));
        proposeParams.put("applicability", requiredStr(params, "applicability"));
        proposeParams.put("supersedes_id", params.get("supersedes_id") == null ? null : String.valueOf(params.get("supersedes_id")));
        return mapOf("entry", wikiService.propose(proposeParams));
    }

    private Map<String, Object> wikiApprove(Map<String, Object> params) {
        try {
            return mapOf("entry", wikiService.approve(requiredStr(params, "entry_id"), "local_user",
                    boolChecks(required(params, "checks"))));
        } catch (IllegalArgumentException e) {
            throw new RpcFault(-32602, e.getMessage());
        } catch (WikiService.KeyNotFoundException e) {
            throw new RpcFault(-32000, "Wiki entry not found");
        }
    }

    private Map<String, Object> wikiQuarantine(Map<String, Object> params) {
        try {
            return mapOf("entry", wikiService.quarantine(requiredStr(params, "entry_id"), requiredStr(params, "reason")));
        } catch (WikiService.KeyNotFoundException e) {
            throw new RpcFault(-32000, "Wiki entry not found");
        } catch (IllegalArgumentException e) {
            throw new RpcFault(-32602, e.getMessage());
        }
    }

    private Map<String, Object> wikiHistory(Map<String, Object> params) {
        try {
            return mapOf("versions", wikiService.history(requiredStr(params, "entry_id")));
        } catch (WikiService.KeyNotFoundException e) {
            throw new RpcFault(-32000, "Wiki entry not found");
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Boolean> boolChecks(Object raw) {
        if (!(raw instanceof Map<?, ?> m)) throw new RpcFault(-32602, "checks must be an object");
        Map<String, Boolean> out = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : m.entrySet()) out.put(String.valueOf(e.getKey()), Boolean.TRUE.equals(e.getValue()));
        return out;
    }

    private Map<String, Object> skillCandidateReview(Map<String, Object> params) {
        try {
            return mapOf("candidate", skillLearning.review(requiredStr(params, "candidate_id"), "local_user",
                    boolChecks(required(params, "checks"))));
        } catch (IllegalArgumentException e) {
            throw new RpcFault(-32602, e.getMessage());
        } catch (SkillLearningService.KeyNotFoundException e) {
            throw new RpcFault(-32000, "Skill candidate not found");
        }
    }

    private Map<String, Object> skillCandidateQuarantine(Map<String, Object> params) {
        rsi.lock.lock();
        try {
            Map<String, Object> candidate;
            try {
                candidate = skillLearning.quarantine(requiredStr(params, "candidate_id"), requiredStr(params, "reason"));
            } catch (SkillLearningService.KeyNotFoundException e) {
                throw new RpcFault(-32000, "Skill candidate not found");
            }
            if (candidate.get("promoted_skill") != null && !String.valueOf(candidate.get("promoted_skill")).isEmpty()) {
                List<Map<String, Object>> skillList = skills();
                for (Map<String, Object> skill : skillList) {
                    if (candidate.get("id") != null && candidate.get("id").equals(skill.get("candidate_id"))) {
                        skill.put("enabled", false);
                    }
                }
                db.setJson("skills", skillList);
            }
            return mapOf("candidate", candidate);
        } finally {
            rsi.lock.unlock();
        }
    }

    private Map<String, Object> remember(String title, String summary, String content, String runId) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("title", title);
        params.put("summary", summary);
        params.put("content", content);
        params.put("source_ref", runId);
        params.put("source_type", runId != null ? "run" : "manual");
        return memoryService.create(params);
    }

    // ================================================================ automations

    private Map<String, Object> automationList(Map<String, Object> params) {
        try {
            List<Row> rows = db.fetchAll("SELECT data_json FROM automations ORDER BY updated_at DESC");
            List<Map<String, Object>> items = new ArrayList<>();
            for (Row r : rows) items.add(Json.toMap(Json.loads(r.str("data_json", "{}"), null)));
            return mapOf("automations", items);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> automationGet(Map<String, Object> params) {
        try {
            Row row = db.fetchOne("SELECT data_json FROM automations WHERE id=?", requiredStr(params, "automation_id"));
            if (row == null) throw new RpcFault(-32000, "Automation not found");
            return mapOf("automation", Json.toMap(Json.loads(row.str("data_json", "{}"), null)));
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> automationCreate(Map<String, Object> params) {
        String kind = requiredStr(params, "kind");
        if (!Set.of("once", "interval", "cron").contains(kind)) throw new RpcFault(-32602, "Invalid automation kind");
        String stamp = Util.now(), aid = Util.uid();
        Map<String, Object> schedule = new LinkedHashMap<>();
        schedule.put("kind", kind);
        schedule.put("run_at", params.get("run_at"));
        schedule.put("interval_seconds", params.get("interval_seconds"));
        schedule.put("cron_expr", params.get("cron_expr"));
        schedule.put("timezone", params.getOrDefault("timezone", "UTC"));
        String nextAt = nextSchedule(schedule, stamp);
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", aid);
        item.put("title", requiredStr(params, "title"));
        item.put("prompt", requiredStr(params, "prompt"));
        item.put("conversation_id", params.get("conversation_id"));
        item.put("status", "active");
        item.put("schedule", schedule);
        item.put("next_run_at", nextAt);
        item.put("last_run_at", null);
        item.put("last_run_id", null);
        item.put("created_at", stamp);
        item.put("updated_at", stamp);
        try {
            db.execute("INSERT INTO automations VALUES(?,?,?,?,?)", aid, Json.dumps(item), "active", nextAt, stamp);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return mapOf("automation", item);
    }

    private static final DateTimeFormatter ISO_Z = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(java.time.ZoneOffset.UTC);

    private static Instant parseIsoInstant(String value) {
        String normalized = value.replace("Z", "+00:00");
        try {
            return OffsetDateTime.parse(normalized).toInstant();
        } catch (Exception e) {
            return LocalDateTime.parse(normalized).toInstant(java.time.ZoneOffset.UTC);
        }
    }

    private static String formatInstant(Instant instant) {
        return DateTimeFormatter.ISO_INSTANT.format(instant.truncatedTo(java.time.temporal.ChronoUnit.SECONDS));
    }

    private String nextSchedule(Map<String, Object> schedule, String base) {
        String kind = String.valueOf(schedule.get("kind"));
        if ("once".equals(kind)) {
            Object runAt = schedule.get("run_at");
            if (runAt == null || String.valueOf(runAt).isEmpty()) throw new RpcFault(-32602, "run_at is required");
            try {
                return formatInstant(parseIsoInstant(String.valueOf(runAt)));
            } catch (Exception e) {
                throw new RpcFault(-32602, "run_at must be an ISO datetime");
            }
        }
        if ("interval".equals(kind)) {
            int seconds = intParam(schedule, "interval_seconds", 0);
            if (seconds < 1) throw new RpcFault(-32602, "interval_seconds must be positive");
            return formatInstant(parseIsoInstant(base).plusSeconds(seconds));
        }
        Object cronExpr = schedule.get("cron_expr");
        if (cronExpr == null || String.valueOf(cronExpr).isEmpty()) throw new RpcFault(-32602, "cron_expr is required");
        ZoneId zone;
        try {
            zone = ZoneId.of(String.valueOf(schedule.getOrDefault("timezone", "UTC")));
        } catch (Exception e) {
            throw new RpcFault(-32602, "timezone must be a valid IANA timezone");
        }
        try {
            com.cronutils.model.definition.CronDefinition definition =
                    com.cronutils.model.definition.CronDefinitionBuilder.instanceDefinitionFor(com.cronutils.model.CronType.UNIX);
            com.cronutils.parser.CronParser parser = new com.cronutils.parser.CronParser(definition);
            com.cronutils.model.Cron parsedCron = parser.parse(String.valueOf(cronExpr));
            com.cronutils.model.time.ExecutionTime execution = com.cronutils.model.time.ExecutionTime.forCron(parsedCron);
            ZonedDateTime localBase = parseIsoInstant(base).atZone(zone);
            java.util.Optional<ZonedDateTime> next = execution.nextExecution(localBase);
            if (next.isEmpty()) throw new RpcFault(-32602, "cron_expr has no next execution");
            return formatInstant(next.get().toInstant());
        } catch (RpcFault f) {
            throw f;
        } catch (Exception e) {
            throw new RpcFault(-32602, "Invalid cron expression: " + e.getMessage());
        }
    }

    private Map<String, Object> automationState(String aid, String status) {
        Map<String, Object> item = Json.toMap(automationGet(mapOf("automation_id", aid)).get("automation"));
        String current = String.valueOf(item.get("status"));
        Map<String, Set<String>> allowed = Map.of("active", Set.of("paused", "cancelled"), "paused", Set.of("active", "cancelled"));
        if (!allowed.getOrDefault(current, Set.of()).contains(status)) {
            throw new RpcFault(-32001, "Cannot change automation from " + current + " to " + status);
        }
        item.put("status", status);
        item.put("updated_at", Util.now());
        if ("active".equals(status)) {
            item.put("next_run_at", nextSchedule(Json.toMap(item.get("schedule")), String.valueOf(item.get("updated_at"))));
        } else if (!"completed".equals(status)) {
            item.put("next_run_at", null);
        }
        try {
            db.execute("UPDATE automations SET data_json=?,status=?,next_run_at=?,updated_at=? WHERE id=?",
                    Json.dumps(item), status, item.get("next_run_at"), item.get("updated_at"), aid);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        return mapOf("automation", item);
    }

    private void startAutomationLoop() {
        automationRunning = true;
        automationThread = new Thread(() -> {
            while (automationRunning && !closed) {
                try {
                    Thread.sleep(1000);
                    String stamp = Util.now();
                    List<Row> rows = db.fetchAll("SELECT data_json FROM automations WHERE status='active' AND next_run_at<=?", stamp);
                    for (Row row : rows) {
                        Map<String, Object> item = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                        String aid = String.valueOf(item.get("id"));
                        if (!triggeringAutomations.add(aid)) continue;
                        executor.submit(() -> triggerAutomation(item));
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception e) {
                    try {
                        Thread.sleep(2000);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        }, "automation-loop");
        automationThread.setDaemon(true);
        automationThread.start();
    }

    private void triggerAutomation(Map<String, Object> item) {
        String aid = String.valueOf(item.get("id"));
        try {
            Map<String, Object> run = claimAutomationOccurrence(aid);
            if (run == null) return;
            CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
            running.put(String.valueOf(run.get("id")), future);
            executor.submit(() -> {
                try {
                    future.complete(executeRun(run, null, null, null, null));
                } catch (Throwable t) {
                    future.completeExceptionally(t);
                } finally {
                    running.remove(String.valueOf(run.get("id")));
                }
            });
        } catch (Exception e) {
            log.warn("Automation trigger failed: {}", e.getMessage());
        } finally {
            triggeringAutomations.remove(aid);
        }
    }

    /** Claim a due occurrence and create its message/run in one SQLite transaction. */
    private Map<String, Object> claimAutomationOccurrence(String automationId) {
        try {
            return db.immediateTransaction(c -> {
                Row row = Database.queryOne(c, "SELECT data_json FROM automations WHERE id=?", automationId);
                if (row == null) return null;
                Map<String, Object> item = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                String stamp = Util.now();
                String scheduledFor = item.get("next_run_at") == null ? null : String.valueOf(item.get("next_run_at"));
                if (!"active".equals(item.get("status")) || scheduledFor == null || scheduledFor.compareTo(stamp) > 0) {
                    return null;
                }
                Row previous = Database.queryOne(c,
                        "SELECT 1 FROM runs WHERE source='automation' AND source_id=? AND status IN ('pending','running') LIMIT 1", automationId);
                if (previous != null) {
                    if (!"once".equals(Json.toMap(item.get("schedule")).get("kind"))) {
                        item.put("next_run_at", nextSchedule(Json.toMap(item.get("schedule")), stamp));
                        item.put("updated_at", stamp);
                        Database.update(c, "UPDATE automations SET data_json=?,next_run_at=?,updated_at=? WHERE id=?",
                                Json.dumps(item), item.get("next_run_at"), stamp, automationId);
                        return null;
                    }
                    return null;
                }
                Row seen = Database.queryOne(c,
                        "SELECT 1 FROM automation_occurrences WHERE automation_id=? AND scheduled_for=?", automationId, scheduledFor);
                // The scheduled timestamp identifies an occurrence across scheduler
                // restarts, preventing a due tick from creating a second run.
                if (seen != null) return null;
                String cid = item.get("conversation_id") == null ? null : String.valueOf(item.get("conversation_id"));
                if (cid == null || cid.isEmpty()) {
                    cid = Util.uid();
                    Database.update(c, "INSERT INTO conversations(id,title,created_at,updated_at) VALUES(?,?,?,?)",
                            cid, clip(str(item.get("title")), 120), stamp, stamp);
                    item.put("conversation_id", cid);
                }
                Database.update(c, "INSERT INTO messages(conversation_id,role,content,name,tool_call_id,tool_calls_json,reasoning,created_at) "
                        + "VALUES(?,?,?,?,?,?,?,?)", cid, "user", item.get("prompt"), null, null, "[]", null, stamp);
                Database.update(c, "UPDATE conversations SET updated_at=? WHERE id=?", stamp, cid);
                String rid = Util.uid();
                Map<String, Object> run = new LinkedHashMap<>();
                run.put("id", rid);
                run.put("conversation_id", cid);
                run.put("status", "pending");
                run.put("user_message", item.get("prompt"));
                run.put("created_at", stamp);
                run.put("started_at", null);
                run.put("updated_at", stamp);
                run.put("completed_at", null);
                run.put("error", null);
                run.put("stop_reason", null);
                run.put("recovered_from_run_id", null);
                run.put("source", "automation");
                run.put("source_id", automationId);
                run.put("scheduled_for", scheduledFor);
                run.put("triggered_at", stamp);
                run.put("mode", "normal");
                Database.update(c, "INSERT INTO runs VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                        run.get("id"), run.get("conversation_id"), run.get("status"), run.get("user_message"),
                        run.get("created_at"), run.get("started_at"), run.get("updated_at"), run.get("completed_at"),
                        run.get("error"), run.get("stop_reason"), run.get("recovered_from_run_id"), run.get("source"),
                        run.get("source_id"), run.get("scheduled_for"), run.get("triggered_at"), run.get("mode"));
                String triggerId = RuntimePolicy.sha256Hex((automationId + "\0" + scheduledFor).getBytes(StandardCharsets.UTF_8));
                Database.update(c, "INSERT INTO automation_occurrences VALUES(?,?,?,?,?,?)",
                        triggerId, automationId, scheduledFor, rid, "pending", stamp);
                item.put("last_run_at", stamp);
                item.put("last_run_id", rid);
                if ("once".equals(Json.toMap(item.get("schedule")).get("kind"))) {
                    item.put("status", "completed");
                    item.put("next_run_at", null);
                } else {
                    item.put("next_run_at", nextSchedule(Json.toMap(item.get("schedule")), stamp));
                }
                item.put("updated_at", stamp);
                Database.update(c, "UPDATE automations SET data_json=?,status=?,next_run_at=?,updated_at=? WHERE id=?",
                        Json.dumps(item), item.get("status"), item.get("next_run_at"), stamp, automationId);
                return run;
            });
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private void restoreAutomationRuns() {
        // A claimed-but-not-started Run is resumed once. A Run that was already
        // executing at a crash is interrupted, never silently repeated.
        try {
            db.execute("UPDATE runs SET status='interrupted',stop_reason='host_restart',updated_at=? "
                    + "WHERE source='automation' AND status='running'", Util.now());
            db.execute("UPDATE automation_occurrences SET state='interrupted' WHERE run_id IN "
                    + "(SELECT id FROM runs WHERE source='automation' AND status='interrupted')");
            List<Row> rows = db.fetchAll("SELECT * FROM runs WHERE source='automation' AND status='pending'");
            for (Row row : rows) {
                Map<String, Object> run = Json.toMap(row);
                CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
                running.put(String.valueOf(run.get("id")), future);
                executor.submit(() -> {
                    try {
                        future.complete(executeRun(run, null, null, null, null));
                    } catch (Throwable t) {
                        future.completeExceptionally(t);
                    } finally {
                        running.remove(String.valueOf(run.get("id")));
                    }
                });
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    // ================================================================ computer

    private Map<String, Object> computerRequestPermission(Map<String, Object> params) {
        Object permission = params.get("permission");
        if (!Set.of("accessibility", "screen_recording").contains(String.valueOf(permission))) {
            throw new RpcFault(-32602, "Invalid permission");
        }
        try {
            return computer.permission(String.valueOf(permission));
        } catch (RuntimeException e) {
            throw new RpcFault(-32001, e.getMessage());
        }
    }

    private Map<String, Object> computerLatestObservation(Map<String, Object> params) {
        Object saved = db.getJson("computer_latest_observation", mapOf("run_id", null, "event_time", null, "observation", null));
        return saved instanceof Map<?, ?> m ? Json.toMap(m) : new LinkedHashMap<>();
    }

    private void storeObservation(Map<String, Object> observation) {
        db.setJson("computer_latest_observation", observation);
    }

    // ================================================================ service tools (tool_call)

    @SuppressWarnings("unchecked")
    @Override
    public Object toolCall(String name, Map<String, Object> arguments, String runId, String mode) {
        Map<String, Object> run = Json.toMap(runGet(mapOf("run_id", runId)).get("run"));
        String conversationId = run.get("conversation_id") == null ? null : String.valueOf(run.get("conversation_id"));
        switch (name) {
            case "history_search": {
                String query = requiredStr(arguments, "query");
                int limit = Math.max(1, Math.min(intParam(arguments, "limit", 20), 100));
                try {
                    List<Row> rows = db.fetchAll(
                            "SELECT id,role,content,name,created_at FROM messages WHERE conversation_id=? AND content LIKE ? ORDER BY id DESC LIMIT ?",
                            conversationId, "%" + query + "%", limit);
                    List<Map<String, Object>> matches = new ArrayList<>();
                    for (Row r : rows) matches.add(Json.toMap(r));
                    return mapOf("matches", matches);
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            }
            case "session_search":
                return conversationSearch(arguments);
            case "history_read": {
                int offset = Math.max(0, intParam(arguments, "offset", 0));
                int limit = Math.max(1, Math.min(intParam(arguments, "limit", 50), 200));
                try {
                    List<Row> rows = db.fetchAll(
                            "SELECT id,role,content,name,tool_call_id,reasoning,created_at FROM messages WHERE conversation_id=? ORDER BY id LIMIT ? OFFSET ?",
                            conversationId, limit, offset);
                    List<Map<String, Object>> messages = new ArrayList<>();
                    for (Row r : rows) messages.add(Json.toMap(r));
                    return mapOf("messages", messages, "offset", offset);
                } catch (SQLException e) {
                    throw new IllegalStateException(e);
                }
            }
            case "memory_list": {
                Map<String, Object> data = memoryService.list();
                String status = arguments.get("status") == null ? null : String.valueOf(arguments.get("status"));
                if (status != null && Set.of("active", "archived", "candidates", "quarantined").contains(status)) {
                    return mapOf("memories", data.get(status), "core", data.get("core"));
                }
                return data;
            }
            case "wiki_search":
                return mapOf("entries", wikiService.search(requiredStr(arguments, "query"), intParam(arguments, "limit", 20)));
            case "wiki_read": {
                Map<String, Object> entry;
                try {
                    entry = wikiService.get(requiredStr(arguments, "entry_id"));
                } catch (WikiService.KeyNotFoundException e) {
                    throw new IllegalArgumentException("wiki entry not found");
                }
                if (!"active".equals(entry.get("status"))) throw new IllegalArgumentException("wiki entry is not active");
                return mapOf("entry", entry);
            }
            case "wiki_propose": {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("title", requiredStr(arguments, "title"));
                p.put("summary", requiredStr(arguments, "summary"));
                p.put("content", requiredStr(arguments, "content"));
                p.put("source_type", requiredStr(arguments, "source_type"));
                p.put("source_ref", requiredStr(arguments, "source_ref"));
                p.put("applicability", requiredStr(arguments, "applicability"));
                p.put("supersedes_id", arguments.get("supersedes_id") == null ? null : String.valueOf(arguments.get("supersedes_id")));
                return mapOf("entry", wikiService.propose(p));
            }
            case "memory_read": {
                try {
                    String memoryId = requiredStr(arguments, "memory_id");
                    Map<String, Object> memory = memoryService.get(memoryId, false);
                    if (!"active".equals(memory.get("status"))) throw new IllegalArgumentException("memory is not active");
                    return mapOf("memory", memoryService.get(memoryId, true));
                } catch (MemoryService.KeyNotFoundException e) {
                    throw new IllegalArgumentException("memory not found");
                }
            }
            case "memory_create": {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("title", requiredStr(arguments, "title"));
                p.put("summary", requiredStr(arguments, "summary"));
                p.put("content", requiredStr(arguments, "content"));
                p.put("source_ref", runId);
                p.put("source_type", "run");
                return mapOf("memory", memoryService.create(p));
            }
            case "memory_update": {
                String memoryId = requiredStr(arguments, "memory_id");
                Map<String, Object> changes = new LinkedHashMap<>();
                for (String key : List.of("title", "summary", "content")) {
                    if (arguments.containsKey(key)) changes.put(key, arguments.get(key));
                }
                changes.put("source_ref", runId);
                changes.put("source_type", "run");
                try {
                    return mapOf("memory", memoryService.update(memoryId, changes));
                } catch (MemoryService.KeyNotFoundException e) {
                    throw new IllegalArgumentException("memory not found");
                }
            }
            case "memory_archive": {
                try {
                    return mapOf("memory", memoryService.archive(requiredStr(arguments, "memory_id"),
                            arguments.get("reason") == null ? "agent_tool" : String.valueOf(arguments.get("reason"))));
                } catch (MemoryService.KeyNotFoundException e) {
                    throw new IllegalArgumentException("memory not found");
                }
            }
            case "core_memory_update": {
                Map<String, Object> p = new LinkedHashMap<>();
                String key = requiredStr(arguments, "key");
                p.put("title", "Core memory: " + key);
                p.put("summary", "Proposed core fact or preference");
                p.put("content", requiredStr(arguments, "value"));
                p.put("core_key", key);
                p.put("source_ref", runId);
                p.put("source_type", "run");
                return mapOf("candidate", memoryService.create(p));
            }
            case "core_memory_remove":
                return mapOf("entries", memoryService.removeCore(requiredStr(arguments, "key")));
            case "task_create": {
                List<Map<String, Object>> steps = new ArrayList<>();
                if (arguments.get("steps") instanceof List<?> l) for (Object o : l) if (o instanceof Map<?, ?> m) steps.add(Json.toMap(m));
                List<Object> constraints = arguments.get("constraints") instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>();
                List<Object> successCriteria = arguments.get("success_criteria") instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>();
                Map<String, Object> task = taskService.create(requiredStr(arguments, "title"), requiredStr(arguments, "goal"),
                        str(arguments.get("description")), steps, constraints, successCriteria,
                        conversationId, runId, "plan".equals(mode) ? "pending" : "active");
                return mapOf("task", task);
            }
            case "task_update": {
                String taskId = requiredStr(arguments, "task_id");
                Map<String, Object> changes = new LinkedHashMap<>(arguments);
                changes.remove("task_id");
                try {
                    return mapOf("task", taskService.update(taskId, changes, runId));
                } catch (TaskService.KeyNotFoundException e) {
                    throw new IllegalArgumentException("task not found");
                }
            }
            case "task_get": {
                try {
                    return mapOf("task", taskService.get(requiredStr(arguments, "task_id")));
                } catch (TaskService.KeyNotFoundException e) {
                    throw new IllegalArgumentException("task not found");
                }
            }
            case "task_list": {
                List<Map<String, Object>> tasks = taskService.list(Math.max(1, Math.min(intParam(arguments, "limit", 100), 500)),
                        arguments.get("status") == null ? null : String.valueOf(arguments.get("status")), null);
                return mapOf("tasks", tasks, "count", tasks.size());
            }
            case "skill_read":
            case "skill_resource_read":
                return skillRead(name, arguments);
            case "evidence_search": {
                List<Map<String, Object>> items = evidence.search(requiredStr(arguments, "query"),
                        arguments.get("run_id") == null ? null : String.valueOf(arguments.get("run_id")),
                        arguments.get("kind") == null ? null : String.valueOf(arguments.get("kind")),
                        intParam(arguments, "limit", 20));
                return mapOf("evidence", items, "count", items.size());
            }
            case "evidence_read": {
                try {
                    return mapOf("evidence", evidence.get(requiredStr(arguments, "evidence_id")));
                } catch (EvidenceStore.KeyNotFoundException e) {
                    throw new IllegalArgumentException("evidence not found");
                }
            }
            case "automation_create":
                return automationCreate(arguments);
            case "automation_list":
                return automationList(arguments);
            case "automation_get":
                return automationGet(arguments);
            case "automation_pause":
                return automationState(requiredStr(arguments, "automation_id"), "paused");
            case "automation_resume":
                return automationState(requiredStr(arguments, "automation_id"), "active");
            case "automation_cancel":
                return automationState(requiredStr(arguments, "automation_id"), "cancelled");
            default:
                throw new IllegalArgumentException("Unsupported service tool: " + name);
        }
    }

    private Map<String, Object> skillRead(String name, Map<String, Object> arguments) {
        String skillName = requiredStr(arguments, "name");
        String scope = arguments.get("scope") == null ? null : String.valueOf(arguments.get("scope"));
        List<Map<String, Object>> sorted = new ArrayList<>(skills());
        sorted.sort((a, b) -> Boolean.compare(!"project".equals(a.get("scope")), !"project".equals(b.get("scope"))));
        Map<String, Object> skill = null;
        for (Map<String, Object> item : sorted) {
            if (skillName.equals(item.get("name")) && Boolean.TRUE.equals(item.get("enabled"))
                    && (scope == null || scope.equals(item.get("scope")))) {
                skill = item;
                break;
            }
        }
        if (skill == null) throw new IllegalArgumentException("skill not found or disabled");
        Path skillPath = Path.of(String.valueOf(skill.get("location"))).toAbsolutePath().normalize();
        Path root = skillPath.getParent();
        try {
            if (Files.exists(skillPath)) skillPath = skillPath.toRealPath();
        } catch (IOException ignored) {
        }
        Path resource = "skill_read".equals(name) ? skillPath
                : root.resolve(requiredStr(arguments, "path")).toAbsolutePath().normalize();
        if (!resource.startsWith(root)) throw new SecurityException("skill resource path escapes the skill directory");
        if (!Files.isRegularFile(resource)) throw new IllegalArgumentException("skill resource not found");
        String content;
        try {
            content = Files.readString(resource, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        int budget = "skill_read".equals(name) ? 12_000 : 20_000;
        Map<String, Object> skillRef = new LinkedHashMap<>();
        skillRef.put("name", skillName);
        skillRef.put("scope", skill.get("scope"));
        skillRef.put("version", skill.getOrDefault("version", 1));
        skillRef.put("hash", SkillTrials.fingerprint(content));
        skillRef.put("experiment_id", skill.get("experiment_id"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("skill", skillName);
        out.put("path", root.relativize(resource).toString().replace("\\", "/"));
        out.put("skill_ref", skillRef);
        out.put("content", clip(content, budget));
        out.put("truncated", content.length() > budget);
        return out;
    }

    // ================================================================ skills management

    public List<Map<String, Object>> skills() {
        Object saved = db.getJson("skills", new ArrayList<>());
        List<Map<String, Object>> skillList = new ArrayList<>();
        Set<String> known = new LinkedHashSet<>();
        if (saved instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> m) {
                    Map<String, Object> item = Json.toMap(m);
                    skillList.add(item);
                    known.add(item.get("name") + "\u0000" + item.get("scope"));
                }
            }
        }
        Map<String, Path> roots = new LinkedHashMap<>();
        roots.put("project", settings.getDataDir().resolve("skills").resolve("project"));
        roots.put("user", settings.getUserSkillsDir());
        for (Map.Entry<String, Path> entry : roots.entrySet()) {
            String scope = entry.getKey();
            Path root = entry.getValue();
            if (!Files.isDirectory(root)) continue;
            try (var stream = Files.list(root)) {
                for (Path folder : stream.sorted().toList()) {
                    if (!Files.isDirectory(folder) || Files.isSymbolicLink(folder)
                            || known.contains(folder.getFileName() + "\u0000" + scope)) continue;
                    Path skillFile = folder.resolve("SKILL.md");
                    try {
                        if (!Files.isRegularFile(skillFile) || Files.isSymbolicLink(skillFile) || Files.size(skillFile) > 2 * 1024 * 1024) continue;
                        Map<String, Object> parsed = parseSkillDocument(Files.readString(skillFile, StandardCharsets.UTF_8));
                        Map<String, Object> metadata = Json.toMap(parsed.get("metadata"));
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("name", folder.getFileName().toString());
                        item.put("description", metadata.getOrDefault("description", ""));
                        item.put("scope", scope);
                        item.put("location", skillFile.toString());
                        item.put("enabled", true);
                        item.put("discovered", true);
                        skillList.add(item);
                    } catch (IOException ignored) {
                    }
                }
            } catch (IOException ignored) {
            }
        }
        for (Map<String, Object> skill : skillList) {
            Object location = skill.get("location");
            if (location == null || String.valueOf(location).isEmpty()) continue;
            Path root = Path.of(String.valueOf(location)).getParent();
            if (root == null || !Files.isDirectory(root)) continue;
            List<Map<String, Object>> resources = new ArrayList<>();
            try (var stream = Files.walk(root)) {
                for (Path path : stream.sorted().toList()) {
                    if (!Files.isRegularFile(path) || Files.isSymbolicLink(path)) continue;
                    Map<String, Object> r = new LinkedHashMap<>();
                    r.put("path", root.relativize(path).toString().replace("\\", "/"));
                    r.put("size_bytes", Files.size(path));
                    resources.add(r);
                    if (resources.size() >= 100) break;
                }
            } catch (IOException ignored) {
            }
            skill.put("resources", resources);
        }
        return skillList;
    }

    private void migrateUserSkills() {
        Object savedRaw = db.getJson("skills", new ArrayList<>());
        if (!(savedRaw instanceof List<?> savedList)) return;
        boolean changed = false;
        Path oldRoot = settings.getDataDir().resolve("skills").resolve("user").toAbsolutePath().normalize();
        List<Object> updated = new ArrayList<>();
        for (Object o : savedList) {
            if (!(o instanceof Map<?, ?> m)) { updated.add(o); continue; }
            Map<String, Object> item = Json.toMap(m);
            updated.add(item);
            if (!"user".equals(item.get("scope"))) continue;
            Path source = Path.of(str(item.get("location"))).toAbsolutePath().normalize();
            if (!source.startsWith(oldRoot) || !Files.isRegularFile(source)) continue;
            Path destination = settings.getUserSkillsDir().resolve(String.valueOf(item.get("name")));
            try {
                if (!Files.exists(destination)) copyTree(source.getParent(), destination);
                item.put("location", destination.resolve("SKILL.md").toString());
                changed = true;
            } catch (IOException ignored) {
            }
        }
        if (changed) db.setJson("skills", updated);
    }

    private static void copyTree(Path source, Path target) throws IOException {
        try (var stream = Files.walk(source)) {
            for (Path path : stream.toList()) {
                Path dest = target.resolve(source.relativize(path).toString());
                if (Files.isDirectory(path)) Files.createDirectories(dest);
                else {
                    if (dest.getParent() != null) Files.createDirectories(dest.getParent());
                    Files.copy(path, dest, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    @Override
    public Map<String, Object> parseSkillDocument(String content) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (content == null || !content.startsWith("---\n")) return mapOf("metadata", metadata, "instructions", content == null ? "" : content);
        int end = content.indexOf("\n---", 4);
        if (end < 0) return mapOf("metadata", metadata, "instructions", content);
        for (String line : content.substring(4, end).split("\n")) {
            int idx = line.indexOf(':');
            if (idx >= 0) {
                String key = line.substring(0, idx).strip();
                String value = line.substring(idx + 1).strip();
                if (value.length() >= 2 && ((value.startsWith("\"") && value.endsWith("\"")) || (value.startsWith("'") && value.endsWith("'")))) {
                    value = value.substring(1, value.length() - 1);
                }
                metadata.put(key, value);
            }
        }
        return mapOf("metadata", metadata, "instructions", content.substring(end + 4).stripLeading());
    }

    private Map<String, Object> skillInstall(Map<String, Object> params) {
        if (params.get("candidate_id") != null && !String.valueOf(params.get("candidate_id")).isEmpty()) {
            throw new RpcFault(-32001, "Learned Skills require a passing Skill RSI evaluation and final review");
        }
        rsi.lock.lock();
        try {
            return installSkill(params, null, null);
        } finally {
            rsi.lock.unlock();
        }
    }

    @Override
    public Map<String, Object> installSkill(Map<String, Object> params, Map<String, Object> experiment, Map<String, Object> restored) {
        // Only server-owned experiment/history records may carry provenance.
        Map<String, Object> origin = restored != null ? restored
                : (experiment != null && experiment.get("parent") instanceof Map<?, ?> pm ? Json.toMap(pm) : new LinkedHashMap<>());
        Object candidateId = (experiment != null && experiment.get("candidate_id") != null) ? experiment.get("candidate_id") : origin.get("candidate_id");
        Object experimentId = experiment != null ? experiment.get("id")
                : (restored != null ? restored.get("experiment_id") : null);
        String name = requiredStr(params, "name").strip();
        if (!SKILL_NAME_PATTERN.matcher(name).matches() || name.length() > 64) {
            throw new RpcFault(-32602, "Invalid skill name");
        }
        String scope = params.get("scope") == null ? "project" : String.valueOf(params.get("scope"));
        if (!Set.of("project", "user").contains(scope)) throw new RpcFault(-32602, "Skill scope must be project or user");
        String description = str(params.get("description"));
        String instructions = requiredStr(params, "instructions");
        if (KnowledgeScan.anyFlag(KnowledgeScan.scan(name + "\n" + description + "\n" + instructions))) {
            throw new RpcFault(-32602, "Skill contains a secret or instruction pattern");
        }
        List<Map<String, Object>> skillList = skills();
        Map<String, Object> current = null;
        for (Map<String, Object> s : skillList) {
            if (name.equals(s.get("name")) && scope.equals(s.get("scope"))) {
                current = s;
                break;
            }
        }
        Path folder = (("user".equals(scope) ? settings.getUserSkillsDir() : settings.getDataDir().resolve("skills").resolve("project"))).resolve(name);
        Path path = folder.resolve("SKILL.md");
        if (Files.isSymbolicLink(folder) || Files.isSymbolicLink(path)) {
            throw new RpcFault(-32602, "Skill symlinks are not allowed");
        }
        try {
            Files.createDirectories(folder);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        byte[] original = null;
        if (Files.exists(path)) {
            try {
                original = Files.readAllBytes(path);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
        if (experiment != null) {
            String actualHash = original == null ? null
                    : SkillTrials.fingerprint(new String(original, StandardCharsets.UTF_8).replace("\r\n", "\n"));
            Map<String, Object> parent = experiment.get("parent") instanceof Map<?, ?> pm ? Json.toMap(pm) : new LinkedHashMap<>();
            if (!java.util.Objects.equals(actualHash, parent.get("hash"))) {
                throw new IllegalArgumentException("Skill changed since evaluation");
            }
        }
        int previous = current == null ? 0 : RuntimePolicy.intVal(current.getOrDefault("version", 1));
        try {
            Row last = db.fetchOne("SELECT MAX(version) AS n FROM skill_versions WHERE name=? AND scope=?", name, scope);
            int maxVersion = last == null || last.get("n") == null ? 0 : last.intVal("n", 0);
            int version = Math.max(previous, maxVersion) + 1;
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", name);
            item.put("description", description);
            item.put("scope", scope);
            item.put("location", path.toString());
            item.put("enabled", true);
            item.put("candidate_id", candidateId);
            item.put("version", version);
            item.put("experiment_id", experimentId);
            Map<String, Object> saved = new LinkedHashMap<>();
            for (Map.Entry<String, Object> e : item.entrySet()) {
                if (!Set.of("location", "enabled").contains(e.getKey())) saved.put(e.getKey(), e.getValue());
            }
            saved.put("instructions", instructions);
            List<Map<String, Object>> nextSkills = new ArrayList<>();
            for (Map<String, Object> s : skillList) if (s != current) nextSkills.add(s);
            nextSkills.add(item);
            Map<String, Object> candidate = null;
            if (experiment != null && experiment.get("candidate_id") != null && !String.valueOf(experiment.get("candidate_id")).isEmpty()) {
                candidate = skillLearning.get(String.valueOf(experiment.get("candidate_id")));
                candidate.put("status", "promoted");
                candidate.put("promoted_skill", name);
                candidate.put("updated_at", Util.now());
                candidate.put("experiment_id", experimentId);
            }
            Path staged = folder.resolve("." + Util.uid() + ".tmp");
            boolean swapped = false;
            try {
                Files.writeString(staged, SkillTrials.document(saved), StandardCharsets.UTF_8);
                byte[] finalOriginal = original;
                Map<String, Object> finalCandidate = candidate;
                Map<String, Object> finalCurrent = current;
                db.immediateTransaction(c -> {
                    if (finalCurrent != null && finalOriginal != null) {
                        Map<String, Object> oldParsed = parseSkillDocument(new String(finalOriginal, StandardCharsets.UTF_8).replace("\r\n", "\n"));
                        Map<String, Object> oldVersion = new LinkedHashMap<>();
                        oldVersion.put("name", name);
                        oldVersion.put("scope", scope);
                        oldVersion.put("version", previous);
                        oldVersion.put("description", finalCurrent.getOrDefault("description", ""));
                        oldVersion.put("instructions", stripTrailingNewlines(String.valueOf(oldParsed.get("instructions"))));
                        oldVersion.put("candidate_id", finalCurrent.get("candidate_id"));
                        oldVersion.put("experiment_id", finalCurrent.get("experiment_id"));
                        Database.update(c, "INSERT OR IGNORE INTO skill_versions VALUES(?,?,?,?,?,?)",
                                Util.uid(), name, scope, previous, Json.dumps(oldVersion), Util.now());
                    }
                    Database.update(c, "INSERT INTO skill_versions VALUES(?,?,?,?,?,?)",
                            Util.uid(), name, scope, version, Json.dumps(saved), Util.now());
                    Database.update(c, "INSERT OR REPLACE INTO kv VALUES('skills',?)", Json.dumps(nextSkills));
                    if (finalCandidate != null) {
                        int changed = Database.update(c,
                                "UPDATE skill_candidates SET status='promoted',data_json=?,updated_at=? WHERE id=? AND status='approved'",
                                Json.dumps(finalCandidate), Util.now(), candidateId);
                        if (changed != 1) throw new IllegalArgumentException("Candidate no longer approved");
                    }
                    if (experiment != null) {
                        experiment.put("status", "promoted");
                        experiment.put("version", version);
                        experiment.put("updated_at", Util.now());
                        int changed = Database.update(c,
                                "UPDATE skill_experiments SET status='promoted',data_json=?,updated_at=? WHERE id=? AND status='awaiting_review'",
                                Json.dumps(experiment), Util.now(), experimentId);
                        if (changed != 1) throw new IllegalArgumentException("Experiment no longer eligible");
                    }
                    return null;
                });
                byte[] currentBytes = Files.exists(path) ? Files.readAllBytes(path) : null;
                if (!java.util.Arrays.equals(currentBytes, original)) {
                    throw new IllegalArgumentException("Skill changed during publication");
                }
                try {
                    Files.move(staged, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException atomicFailed) {
                    Files.move(staged, path, StandardCopyOption.REPLACE_EXISTING);
                }
                swapped = true;
            } catch (RuntimeException e) {
                if (swapped) {
                    try {
                        if (original == null) Files.deleteIfExists(path);
                        else Files.write(path, original);
                    } catch (IOException ignored) {
                    }
                }
                throw e;
            } catch (SQLException | IOException e) {
                if (swapped) {
                    try {
                        if (original == null) Files.deleteIfExists(path);
                        else Files.write(path, original);
                    } catch (IOException ignored) {
                    }
                }
                throw new IllegalStateException(e);
            } finally {
                try {
                    Files.deleteIfExists(staged);
                } catch (IOException ignored) {
                }
            }
            return mapOf("skill", item);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> skillHistory(Map<String, Object> params) {
        String name = requiredStr(params, "name"), scope = requiredStr(params, "scope");
        try {
            List<Row> rows = db.fetchAll("SELECT data_json,created_at FROM skill_versions WHERE name=? AND scope=? ORDER BY version DESC", name, scope);
            List<Map<String, Object>> versions = new ArrayList<>();
            for (Row row : rows) {
                Map<String, Object> item = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                item.put("created_at", row.str("created_at"));
                versions.add(item);
            }
            return mapOf("versions", versions);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> skillRestore(Map<String, Object> params) {
        rsi.lock.lock();
        try {
            return restoreVersion(params);
        } finally {
            rsi.lock.unlock();
        }
    }

    @Override
    public Map<String, Object> restoreVersion(Map<String, Object> params) {
        String name = requiredStr(params, "name"), scope = requiredStr(params, "scope");
        int version = RuntimePolicy.intVal(required(params, "version"));
        try {
            Row row = db.fetchOne("SELECT data_json FROM skill_versions WHERE name=? AND scope=? AND version=?", name, scope, version);
            if (row == null) throw new RpcFault(-32000, "Skill version not found");
            Map<String, Object> saved = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
            if (saved.get("candidate_id") != null && !String.valueOf(saved.get("candidate_id")).isEmpty()) {
                Map<String, Object> candidate;
                try {
                    candidate = skillLearning.get(String.valueOf(saved.get("candidate_id")));
                } catch (SkillLearningService.KeyNotFoundException e) {
                    throw new RpcFault(-32000, "Skill candidate not found");
                }
                if ("quarantined".equals(candidate.get("status"))) {
                    throw new RpcFault(-32001, "Quarantined Skill version cannot be restored");
                }
            }
            return installSkill(saved, null, saved);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> skillSetEnabled(Map<String, Object> params) {
        rsi.lock.lock();
        try {
            return setSkillEnabled(params);
        } finally {
            rsi.lock.unlock();
        }
    }

    @Override
    public Map<String, Object> setSkillEnabled(Map<String, Object> params) {
        String name = requiredStr(params, "name"), scope = requiredStr(params, "scope");
        List<Map<String, Object>> skillList = skills();
        Map<String, Object> item = null;
        for (Map<String, Object> s : skillList) {
            if (name.equals(s.get("name")) && scope.equals(s.get("scope"))) {
                item = s;
                break;
            }
        }
        if (item == null) throw new RpcFault(-32000, "Skill not found");
        if (Boolean.TRUE.equals(params.get("enabled")) && item.get("candidate_id") != null && !String.valueOf(item.get("candidate_id")).isEmpty()) {
            try {
                Map<String, Object> candidate = skillLearning.get(String.valueOf(item.get("candidate_id")));
                if ("quarantined".equals(candidate.get("status"))) throw new RpcFault(-32001, "Quarantined Skill cannot be enabled");
            } catch (SkillLearningService.KeyNotFoundException ignored) {
            }
        }
        item.put("enabled", Boolean.TRUE.equals(params.get("enabled")));
        db.setJson("skills", skillList);
        return mapOf("skill", item);
    }

    private Map<String, Object> skillDelete(Map<String, Object> params) {
        rsi.lock.lock();
        try {
            String name = requiredStr(params, "name"), scope = requiredStr(params, "scope");
            List<Map<String, Object>> skillList = skills();
            Map<String, Object> selected = null;
            for (Map<String, Object> s : skillList) {
                if (name.equals(s.get("name")) && scope.equals(s.get("scope"))) {
                    selected = s;
                    break;
                }
            }
            if (selected == null) throw new RpcFault(-32000, "Skill not found");
            Path folder = Path.of(String.valueOf(selected.get("location"))).getParent();
            if (folder != null) deleteRecursively(folder);
            List<Map<String, Object>> remaining = new ArrayList<>();
            for (Map<String, Object> s : skillList) if (s != selected) remaining.add(s);
            db.setJson("skills", remaining);
            return mapOf("deleted", true);
        } finally {
            rsi.lock.unlock();
        }
    }

    private static void deleteRecursively(Path root) {
        try (var stream = Files.walk(root)) {
            List<Path> paths = stream.sorted(java.util.Comparator.reverseOrder()).toList();
            for (Path p : paths) Files.deleteIfExists(p);
        } catch (IOException ignored) {
        }
    }

    // ================================================================ MCP

    private Map<String, Object> mcpConfig() {
        Object saved = db.getJson("mcp", mapOf("servers", new ArrayList<>()));
        return saved instanceof Map<?, ?> m ? Json.toMap(m) : mapOf("servers", new ArrayList<>());
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> serverList(Map<String, Object> mcp) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (mcp.get("servers") instanceof List<?> l) for (Object o : l) if (o instanceof Map<?, ?> m) out.add(Json.toMap(m));
        return out;
    }

    private void saveMcp(Map<String, Object> data) {
        db.setJson("mcp", data);
        try {
            Path path = settings.getDataDir().resolve("mcp.json");
            Files.writeString(path, Json.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(data), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private Map<String, Object> mcpView(Map<String, Object> item) {
        McpManager.McpProcess runtime = mcpManager.servers.get(String.valueOf(item.get("name")));
        String state = Boolean.FALSE.equals(item.get("enabled")) ? "stopped" : "restart_required";
        String error = null;
        List<String> toolNames = new ArrayList<>();
        if (runtime != null) {
            error = runtime.error;
            state = error != null ? "failed" : "running";
            for (Map<String, Object> tool : runtime.tools) toolNames.add(str(tool.get("name")));
        }
        Map<String, Object> sandbox = item.get("sandbox") instanceof Map<?, ?> m ? Json.toMap(m) : new LinkedHashMap<>();
        String filesystem = sandbox.get("filesystem") == null ? "workspace" : String.valueOf(sandbox.get("filesystem"));
        String network = sandbox.get("network") == null ? "denied" : String.valueOf(sandbox.get("network"));
        boolean hostMode = "host".equals(filesystem) && "allowed".equals(network);
        boolean nativeSandbox = Sandbox.isDarwin() && !hostMode;
        boolean supported = hostMode || (nativeSandbox && Set.of("allowed", "denied").contains(network)
                && Set.of("workspace", "readonly").contains(filesystem));
        supported = supported && !Json.truthy(sandbox.get("readable_roots"))
                && !Json.truthy(sandbox.get("writable_roots")) && !Json.truthy(sandbox.get("allowed_domains"));
        if (!Boolean.FALSE.equals(item.get("enabled")) && !supported && runtime == null) {
            state = "unavailable";
            error = "所选沙箱策略在此平台不可用，进程不会启动";
        }
        Map<String, Object> out = new LinkedHashMap<>(item);
        List<String> envNames = new ArrayList<>();
        if (item.get("env") instanceof Map<?, ?> em) for (Object k : em.keySet()) envNames.add(String.valueOf(k));
        envNames.sort(String::compareTo);
        out.put("env_names", envNames);
        out.put("state", state);
        out.put("tool_names", toolNames);
        out.put("error", error);
        out.put("started_at", runtime == null ? null : runtime.startedAt);
        out.put("last_call_at", runtime == null ? null : runtime.lastCallAt);
        out.put("restart_count", runtime == null ? 0 : runtime.restartCount);
        out.put("sandboxed", nativeSandbox);
        out.put("sandbox_backend", nativeSandbox && supported ? "macos-seatbelt" : (hostMode && supported ? "host" : "unavailable"));
        return out;
    }

    private Map<String, Object> mcpAdd(Map<String, Object> params) {
        String name = requiredStr(params, "name");
        String command = requiredStr(params, "command");
        if (!PROVIDER_NAME.matcher(name).matches()) throw new RpcFault(-32602, "Invalid MCP server name");
        Map<String, Object> data = mcpConfig();
        List<Map<String, Object>> servers = serverList(data);
        for (Map<String, Object> s : servers) if (name.equals(s.get("name"))) throw new RpcFault(-32001, "MCP server already exists");
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", name);
        item.put("command", command);
        item.put("args", params.get("args") instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>());
        item.put("cwd", params.get("cwd"));
        item.put("enabled", params.get("enabled") == null || Boolean.TRUE.equals(params.get("enabled")) || "true".equalsIgnoreCase(String.valueOf(params.get("enabled"))));
        item.put("permission", params.getOrDefault("permission", "human_approval"));
        item.put("env", params.get("env") instanceof Map<?, ?> m ? Json.toMap(m) : new LinkedHashMap<>());
        item.put("startup_timeout_seconds", params.get("startup_timeout_seconds") instanceof Number n ? n.doubleValue() : 20.0);
        item.put("call_timeout_seconds", params.get("call_timeout_seconds") instanceof Number n ? n.doubleValue() : 60.0);
        if (params.get("sandbox") instanceof Map<?, ?> sm) {
            item.put("sandbox", Json.toMap(sm));
        } else {
            Map<String, Object> sandbox = new LinkedHashMap<>();
            sandbox.put("filesystem", "workspace");
            sandbox.put("network", "denied");
            sandbox.put("readable_roots", new ArrayList<>());
            sandbox.put("writable_roots", new ArrayList<>());
            sandbox.put("allowed_domains", new ArrayList<>());
            item.put("sandbox", sandbox);
        }
        servers.add(item);
        data.put("servers", servers);
        saveMcp(data);
        return mapOf("server", mcpView(item), "restart_required", true, "config_path", settings.getDataDir().resolve("mcp.json").toString());
    }

    private Map<String, Object> mcpSetEnabled(Map<String, Object> params) {
        Map<String, Object> data = mcpConfig();
        String name = requiredStr(params, "name");
        List<Map<String, Object>> servers = serverList(data);
        Map<String, Object> item = null;
        for (Map<String, Object> s : servers) if (name.equals(s.get("name"))) { item = s; break; }
        if (item == null) throw new RpcFault(-32000, "MCP server not found");
        item.put("enabled", Boolean.TRUE.equals(params.get("enabled")));
        data.put("servers", servers);
        saveMcp(data);
        return mapOf("server", mcpView(item));
    }

    private Map<String, Object> mcpDelete(Map<String, Object> params) {
        Map<String, Object> data = mcpConfig();
        String name = requiredStr(params, "name");
        List<Map<String, Object>> servers = serverList(data);
        int before = servers.size();
        servers.removeIf(s -> name.equals(s.get("name")));
        if (servers.size() == before) throw new RpcFault(-32000, "MCP server not found");
        data.put("servers", servers);
        saveMcp(data);
        return mapOf("deleted", true, "restart_required", true);
    }

    // ================================================================ extensions

    private Map<String, Object> extensionList(Map<String, Object> params) {
        Map<String, Object> mcp = mcpConfig();
        List<Map<String, Object>> skillList = skills();
        List<Map<String, Object>> diagnostics = new ArrayList<>();
        for (Map<String, Object> skill : skillList) {
            Path location = Path.of(str(skill.get("location")));
            if (!Files.isRegularFile(location)) {
                diagnostics.add(mapOf("name", skill.get("name"), "scope", skill.get("scope"), "error", "SKILL.md is missing"));
                continue;
            }
            String content;
            try {
                content = Files.readString(location, StandardCharsets.UTF_8);
            } catch (IOException e) {
                diagnostics.add(mapOf("name", skill.get("name"), "scope", skill.get("scope"), "error", e.getMessage()));
                continue;
            }
            Map<String, Object> parsed = parseSkillDocument(content);
            Map<String, Object> metadata = Json.toMap(parsed.get("metadata"));
            if (str(parsed.get("instructions")).strip().isEmpty()
                    || (metadata.get("name") != null && !metadata.get("name").equals(skill.get("name")))) {
                diagnostics.add(mapOf("name", skill.get("name"), "scope", skill.get("scope"),
                        "error", "Skill metadata is inconsistent or instructions are empty"));
            }
        }
        List<Map<String, Object>> servers = serverList(mcp);
        List<Map<String, Object>> views = new ArrayList<>();
        boolean restartRequired = false;
        for (Map<String, Object> item : servers) {
            views.add(mcpView(item));
            if (!Boolean.FALSE.equals(item.getOrDefault("enabled", true)) && !mcpManager.servers.containsKey(String.valueOf(item.get("name")))) {
                restartRequired = true;
            }
        }
        Map<String, Object> mcpOut = new LinkedHashMap<>();
        mcpOut.put("config_path", settings.getDataDir().resolve("mcp.json").toString());
        mcpOut.put("error", null);
        mcpOut.put("restart_required", restartRequired);
        mcpOut.put("servers", views);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("skills", skillList);
        out.put("skill_candidates", skillLearning.list());
        out.put("skill_diagnostics", diagnostics);
        out.put("mcp", mcpOut);
        return out;
    }

    private Map<String, Object> extensionImportPreview(Map<String, Object> params) {
        String raw = requiredStr(params, "input");
        String scope = params.get("skill_scope") == null ? "project" : String.valueOf(params.get("skill_scope"));
        return mapOf("plan", extensionPlan(raw, scope));
    }

    private Map<String, Object> extensionImportApply(Map<String, Object> params) {
        if (!Boolean.TRUE.equals(params.get("confirmed"))) throw new RpcFault(-32602, "confirmed must be true");
        String raw = requiredStr(params, "input");
        String scope = params.get("skill_scope") == null ? "project" : String.valueOf(params.get("skill_scope"));
        Map<String, Object> plan = extensionPlan(raw, scope);
        String expected = String.valueOf(plan.get("fingerprint"));
        if (!expected.equals(String.valueOf(params.get("fingerprint")))) throw new RpcFault(-32001, "Import plan changed");
        if (plan.get("mcp_configs") instanceof List<?> configs && !configs.isEmpty()) {
            List<Map<String, Object>> installed = new ArrayList<>();
            for (Object config : configs) {
                Map<String, Object> addParams = new LinkedHashMap<>(Json.toMap(config));
                addParams.put("permission", params.getOrDefault("mcp_permission", "human_approval"));
                Map<String, Object> result = mcpAdd(addParams);
                installed.add(Json.toMap(result.get("server")));
            }
            return mapOf("skills", new ArrayList<>(), "mcp_servers", installed, "restart_required", !installed.isEmpty());
        }
        Path temporaryRoot = null;
        Path checkout;
        try {
            String source = String.valueOf(plan.get("source_path"));
            if (Boolean.TRUE.equals(plan.get("requires_download"))) {
                temporaryRoot = Files.createTempDirectory(settings.getDataDir(), "ovi-agent-import-");
                checkout = temporaryRoot.resolve("repository");
                Process process = new ProcessBuilder("git", "clone", "--depth", "1", source, checkout.toString())
                        .redirectErrorStream(true).start();
                String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                if (!process.waitFor(120, TimeUnit.SECONDS) || process.exitValue() != 0) {
                    process.destroyForcibly();
                    throw new RpcFault(-32002, "Extension download failed", mapOf("details", tail(output, 2000)));
                }
            } else {
                checkout = Path.of(source).toAbsolutePath().normalize();
            }
            List<Path> skillFiles = discoverSkillFiles(checkout);
            if (skillFiles.isEmpty()) throw new RpcFault(-32602, "No SKILL.md was found in the extension source");
            List<Map<String, Object>> imported = new ArrayList<>();
            for (Path skillFile : skillFiles) imported.add(installSkillTree(skillFile, scope, raw));
            List<Map<String, Object>> skillRefs = new ArrayList<>();
            for (Map<String, Object> item : imported) skillRefs.add(mapOf("name", item.get("name"), "scope", item.get("scope"), "source", raw));
            return mapOf("skills", skillRefs, "mcp_servers", new ArrayList<>(), "restart_required", false);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            throw new RpcFault(-32002, "Extension import failed", mapOf("details", e.getMessage()));
        } finally {
            if (temporaryRoot != null) deleteRecursively(temporaryRoot);
        }
    }

    private Map<String, Object> extensionPlan(String raw, String scope) {
        String normalized = raw.strip();
        String fingerprint = RuntimePolicy.sha256Hex((scope + "\n" + normalized).getBytes(StandardCharsets.UTF_8));
        Map<String, Object> payload = null;
        try {
            Object parsed = Json.toJava(Json.MAPPER.readTree(normalized));
            if (parsed instanceof Map<?, ?> m) payload = Json.toMap(m);
        } catch (Exception ignored) {
        }
        if (payload != null && payload.get("mcpServers") instanceof Map<?, ?> mcpServers) {
            List<Map<String, Object>> configs = new ArrayList<>();
            List<Map<String, Object>> items = new ArrayList<>();
            for (Map.Entry<?, ?> e : mcpServers.entrySet()) {
                if (!(e.getValue() instanceof Map<?, ?> vm) || vm.get("command") == null) continue;
                Map<String, Object> config = new LinkedHashMap<>();
                config.put("name", String.valueOf(e.getKey()));
                config.put("command", String.valueOf(vm.get("command")));
                config.put("args", vm.get("args") instanceof List<?> l ? new ArrayList<>(l) : new ArrayList<>());
                config.put("cwd", vm.get("cwd"));
                config.put("env", vm.get("env") instanceof Map<?, ?> em ? Json.toMap(em) : new LinkedHashMap<>());
                config.put("enabled", true);
                if (vm.get("sandbox") instanceof Map<?, ?> sm) {
                    config.put("sandbox", Json.toMap(sm));
                } else {
                    config.put("sandbox", mapOf("filesystem", "workspace", "network", "denied"));
                }
                configs.add(config);
                items.add(mapOf("kind", "mcp", "name", String.valueOf(e.getKey()), "source", "inline JSON", "summary", config.get("command")));
            }
            if (configs.isEmpty()) throw new RpcFault(-32602, "mcpServers does not contain a valid server");
            List<String> actions = new ArrayList<>();
            for (Map<String, Object> item : items) actions.add("Add MCP server " + item.get("name"));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("fingerprint", fingerprint);
            out.put("items", items);
            out.put("actions", actions);
            out.put("warnings", List.of("MCP commands will start only after Host restart."));
            out.put("requires_download", false);
            out.put("requires_restart", true);
            out.put("mcp_configs", configs);
            return out;
        }
        String source = normalized.replaceFirst("(?i)^npx\\s+skills\\s+add\\s+", "").strip();
        if (source.length() >= 2 && ((source.startsWith("\"") && source.endsWith("\"")) || (source.startsWith("'") && source.endsWith("'")))) {
            source = source.substring(1, source.length() - 1);
        }
        java.util.regex.Matcher github = GITHUB_REPO.matcher(source);
        boolean isGithub = github.matches();
        String sourcePath;
        String displayName;
        if (isGithub) {
            sourcePath = "https://github.com/" + github.group(1) + "/" + github.group(2) + ".git";
            displayName = github.group(2);
        } else {
            Path local = Path.of(source.replaceFirst("^~", System.getProperty("user.home")));
            if (!Files.exists(local)) {
                throw new RpcFault(-32602, "Extension input must be a GitHub repository, local path, or mcpServers JSON");
            }
            sourcePath = local.toAbsolutePath().normalize().toString();
            String fileName = local.getFileName() == null ? "" : local.getFileName().toString();
            int dot = fileName.lastIndexOf('.');
            displayName = dot > 0 ? fileName.substring(0, dot) : fileName;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("fingerprint", fingerprint);
        out.put("items", List.of(mapOf("kind", "skill", "name", displayName, "source", source, "summary", "Scan and install SKILL.md files", "scope", scope)));
        out.put("actions", List.of("Scan source and install discovered Skills into " + scope + " scope"));
        out.put("warnings", new ArrayList<>());
        out.put("requires_download", isGithub);
        out.put("requires_restart", false);
        out.put("source_path", sourcePath);
        out.put("mcp_configs", new ArrayList<>());
        return out;
    }

    private List<Path> discoverSkillFiles(Path root) {
        List<Path> results = new ArrayList<>();
        try {
            if (Files.isRegularFile(root)) {
                if (root.getFileName().toString().equalsIgnoreCase("skill.md") && !Files.isSymbolicLink(root) && Files.size(root) <= 2 * 1024 * 1024) {
                    results.add(root);
                }
                return results;
            }
            try (var stream = Files.walk(root)) {
                List<Path> candidates = stream.filter(p -> p.getFileName().toString().equals("SKILL.md")).sorted().toList();
                for (Path candidate : candidates) {
                    Path relative = root.relativize(candidate);
                    boolean skip = false;
                    for (Path part : relative) {
                        if (Set.of(".git", "node_modules", ".venv", "dist", "build").contains(part.toString())) { skip = true; break; }
                    }
                    if (skip || Files.isSymbolicLink(candidate) || Files.size(candidate) > 2 * 1024 * 1024) continue;
                    results.add(candidate);
                    if (results.size() >= 100) break;
                }
            }
        } catch (IOException ignored) {
        }
        return results;
    }

    private Map<String, Object> installSkillTree(Path skillFile, String scope, String source) {
        String content;
        try {
            content = Files.readString(skillFile, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new RpcFault(-32602, "Cannot read " + skillFile);
        }
        Map<String, Object> parsed = parseSkillDocument(content);
        Map<String, Object> metadata = Json.toMap(parsed.get("metadata"));
        String name = metadata.get("name") != null ? String.valueOf(metadata.get("name")) : skillFile.getParent().getFileName().toString();
        name = name.toLowerCase().replace("_", "-").replaceAll("[^a-z0-9-]", "-").replaceAll("^-+|-+$", "");
        if (name.length() > 64) name = name.substring(0, 64);
        if (name.isEmpty()) throw new RpcFault(-32602, "Invalid Skill name in " + skillFile);
        String description = metadata.get("description") != null ? String.valueOf(metadata.get("description")) : "Imported from " + source;
        Map<String, Object> installParams = new LinkedHashMap<>();
        installParams.put("name", name);
        installParams.put("description", description);
        installParams.put("instructions", parsed.get("instructions"));
        installParams.put("scope", scope);
        Map<String, Object> result = installSkill(installParams, null, null);
        Map<String, Object> skill = Json.toMap(result.get("skill"));
        Path destination = Path.of(String.valueOf(skill.get("location"))).getParent();
        try (var stream = Files.list(skillFile.getParent())) {
            for (Path child : stream.toList()) {
                String childName = child.getFileName().toString();
                if ("SKILL.md".equals(childName) || Set.of(".git", "node_modules", ".venv").contains(childName)) continue;
                copySkillResource(child, destination.resolve(childName), skillFile.getParent());
            }
        } catch (IOException e) {
            throw new RpcFault(-32602, "Cannot copy skill resources: " + e.getMessage());
        }
        return skill;
    }

    private void copySkillResource(Path source, Path target, Path root) {
        if (Files.isSymbolicLink(source)) throw new RpcFault(-32602, "Skill resources may not contain symlinks: " + source.getFileName());
        Path resolved = source.toAbsolutePath().normalize();
        if (!resolved.startsWith(root.toAbsolutePath().normalize())) throw new RpcFault(-32602, "Skill resource escapes its package");
        try {
            if (Files.isRegularFile(source)) {
                if (Files.size(source) > 20 * 1024 * 1024) throw new RpcFault(-32602, "Skill resource is too large: " + source.getFileName());
                if (target.getParent() != null) Files.createDirectories(target.getParent());
                Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
                return;
            }
            if (Files.isDirectory(source)) {
                Files.createDirectories(target);
                try (var stream = Files.list(source)) {
                    for (Path child : stream.toList()) {
                        String childName = child.getFileName().toString();
                        if (Set.of(".git", "node_modules", ".venv", "dist", "build").contains(childName)) continue;
                        copySkillResource(child, target.resolve(childName), root);
                    }
                }
            }
        } catch (IOException e) {
            throw new RpcFault(-32602, "Cannot copy skill resource: " + e.getMessage());
        }
    }

    // ================================================================ SkillHost implementation

    @Override
    public OviAgentProperties settings() {
        return settings;
    }

    @Override
    public Database db() {
        return db;
    }

    @Override
    public SkillLearningService skillLearning() {
        return skillLearning;
    }

    @Override
    public McpManager mcpManager() {
        return mcpManager;
    }

    @Override
    public ComputerClient computerClient() {
        return computer;
    }

    /** 在真实 Application 上以 trial 执行器跑一次 Run，供 RSI runtime 引擎使用。 */
    @Override
    public Map<String, Object> runTrialRun(Map<String, Object> payload, SkillTrialRunner session, SkillRuntime.RestrictedExecutor executor) {
        Map<String, Object> conversation = conversationCreate(mapOf("title", "Trial"));
        String cid = String.valueOf(Json.toMap(conversation.get("conversation")).get("id"));
        String prompt = String.valueOf(payload.get("prompt"));
        addMessage(cid, mapOf("role", "user", "content", prompt));
        Map<String, Object> run = newRun(cid, prompt, "normal", null, null, null, null, null);
        String runId = String.valueOf(run.get("id"));
        Map<String, Object> result;
        try {
            result = executeRun(run, null, (ModelInvoker) session, executor, null);
        } catch (RpcFault e) {
            SkillRuntime.Session skillSession = session instanceof SkillRuntime.Session s ? s : null;
            if (skillSession != null && skillSession.failed != null) throw skillSession.failed;
            if (!List.of("completed", "failed").contains(String.valueOf(run.get("status")))
                    || run.get("stop_reason") == null || "error".equals(run.get("stop_reason"))) {
                throw e;
            }
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("answer", null);
            out.put("trace", new ArrayList<>());
            out.put("read_step", null);
            out.put("informed", false);
            out.put("stop_reason", run.get("stop_reason"));
            out.put("checkpoint", checkpoints.get(runId) != null);
            return out;
        }
        List<Map<String, Object>> trace = new ArrayList<>();
        Integer readStep = null;
        boolean informed = false;
        try {
            List<Row> events = db.fetchAll(
                    "SELECT data_json FROM events WHERE run_id=? AND type IN ('tool_call','tool_result') ORDER BY sequence", runId);
            Object args = new LinkedHashMap<>();
            for (Row row : events) {
                Map<String, Object> data = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
                if ("tool_call".equals(data.get("type"))) {
                    args = Json.toMap(data.get("tool_call")).get("arguments");
                    continue;
                }
                Map<String, Object> r = Json.toMap(data.get("tool_result"));
                int step = RuntimePolicy.intVal(data.get("step"));
                String tool = str(r.get("tool_name"));
                boolean ok = Boolean.TRUE.equals(r.get("success"))
                        && !("shell".equals(tool) && !str(r.get("output")).startsWith("exit_code=0\n"));
                Map<String, Object> t = new LinkedHashMap<>();
                t.put("tool", tool);
                t.put("ok", ok);
                t.put("step", step);
                t.put("args_hash", SkillTrials.fingerprint(args));
                t.put("result_hash", SkillTrials.fingerprint(str(r.get("output"))));
                trace.add(t);
                if (ok && "skill_read".equals(tool) && readStep == null) readStep = step;
                if (ok && "write_file".equals(tool) && readStep != null && step > readStep) informed = true;
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        Map<String, Object> finalMessage = Json.toMap(result.get("final_message"));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("answer", finalMessage.get("content"));
        out.put("trace", trace);
        out.put("read_step", readStep);
        out.put("informed", informed);
        out.put("stop_reason", run.get("stop_reason"));
        out.put("checkpoint", checkpoints.get(runId) != null);
        return out;
    }

    private static String stripTrailingNewlines(String text) {
        int end = text.length();
        while (end > 0 && text.charAt(end - 1) == '\n') end--;
        return text.substring(0, end);
    }

    public OviAgentProperties properties() {
        return settings;
    }

    // ================================================================ test seams (package-private via public helpers)

    public boolean requestApprovalForTest(String runId, String callId, Map<String, Object> arguments, String reason) {
        return requestApproval(runId, callId, arguments, reason);
    }

    public String skillCatalogForTest() {
        return skillCatalog(skills());
    }

    public Map<String, Object> checkpointsForTest(String runId) {
        Map<String, Object> checkpoint = checkpoints.get(runId);
        return checkpoint == null ? new LinkedHashMap<>() : checkpoint;
    }

    public TaskService taskServiceForTest() {
        return taskService;
    }

    public Map<String, Object> executeRunForTest(String runId, Map<String, Object> recoveryState, ModelInvoker trialModel) {
        String cid;
        try {
            Row row = db.fetchOne("SELECT conversation_id FROM runs WHERE id=?", runId);
            cid = row == null ? null : row.str("conversation_id");
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        Map<String, Object> run = mapOf("id", runId, "conversation_id", cid, "status", "pending", "user_message", "Find memory tools",
                "created_at", Util.now(), "started_at", null, "updated_at", Util.now(), "completed_at", null,
                "error", null, "stop_reason", null, "recovered_from_run_id", null, "source", null, "source_id", null,
                "scheduled_for", null, "triggered_at", null, "mode", "normal");
        return executeRun(run, recoveryState, trialModel, null, null);
    }
}
