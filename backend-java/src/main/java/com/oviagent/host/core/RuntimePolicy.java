package com.oviagent.host.core;

import com.oviagent.host.util.Json;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** 与 Python {@code ovi_agent.runtime_policy} 对齐：三级预算与重复调用守卫。 */
public final class RuntimePolicy {

    private RuntimePolicy() {}

    public static class RuntimePolicyError extends RuntimeException {
        private final String stopReason;

        public RuntimePolicyError(String message, String stopReason) {
            super(message);
            this.stopReason = stopReason;
        }

        public String stopReason() {
            return stopReason;
        }
    }

    public static class BudgetDecision {
        public final String status;
        public final String reason;
        public final int chargeableTokens;
        public final int modelCalls;

        public BudgetDecision(String status, String reason, int chargeableTokens, int modelCalls) {
            this.status = status;
            this.reason = reason;
            this.chargeableTokens = chargeableTokens;
            this.modelCalls = modelCalls;
        }

        public boolean shouldWarn() { return "warning".equals(status); }
        public boolean shouldFinalize() { return "finalizing".equals(status); }
        public boolean exceeded() { return "exceeded".equals(status); }
    }

    public static class RunBudgetConfig {
        public int warningTokens = 80_000;
        public int finalizationTokens = 100_000;
        public int hardTokens = 120_000;
        public int warningModelCalls = 16;
        public int finalizationModelCalls = 20;
        public int hardModelCalls = 24;

        public RunBudgetConfig() {}

        public RunBudgetConfig(int warningTokens, int finalizationTokens, int hardTokens,
                               int warningModelCalls, int finalizationModelCalls, int hardModelCalls) {
            if (!(0 < warningTokens && warningTokens < finalizationTokens && finalizationTokens < hardTokens)) {
                throw new IllegalArgumentException("token budget thresholds must increase");
            }
            if (!(0 < warningModelCalls && warningModelCalls < finalizationModelCalls && finalizationModelCalls < hardModelCalls)) {
                throw new IllegalArgumentException("model call budget thresholds must increase");
            }
            this.warningTokens = warningTokens;
            this.finalizationTokens = finalizationTokens;
            this.hardTokens = hardTokens;
            this.warningModelCalls = warningModelCalls;
            this.finalizationModelCalls = finalizationModelCalls;
            this.hardModelCalls = hardModelCalls;
        }
    }

    /** 按累计 token 和模型调用次数分级预警、收尾与停止。 */
    public static class RunBudget {
        public final RunBudgetConfig config;

        public RunBudget(RunBudgetConfig config) {
            this.config = config == null ? new RunBudgetConfig() : config;
        }

        public BudgetDecision evaluate(Map<String, Object> usage, int modelCalls) {
            int tokens = intVal(usage == null ? null : usage.get("input_tokens"))
                    + intVal(usage == null ? null : usage.get("output_tokens"));
            if (tokens >= config.hardTokens || modelCalls >= config.hardModelCalls) {
                String reason = tokens >= config.hardTokens ? "tokens" : "model_calls";
                return new BudgetDecision("exceeded", reason, tokens, modelCalls);
            }
            if (tokens >= config.finalizationTokens || modelCalls >= config.finalizationModelCalls) {
                String reason = tokens >= config.finalizationTokens ? "tokens" : "model_calls";
                return new BudgetDecision("finalizing", reason, tokens, modelCalls);
            }
            if (tokens >= config.warningTokens || modelCalls >= config.warningModelCalls) {
                String reason = tokens >= config.warningTokens ? "tokens" : "model_calls";
                return new BudgetDecision("warning", reason, tokens, modelCalls);
            }
            return new BudgetDecision("normal", null, tokens, modelCalls);
        }

        public Map<String, Object> eventFields(BudgetDecision d) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("run_budget_status", d.status);
            out.put("run_budget_reason", d.reason);
            out.put("run_budget_chargeable_tokens", d.chargeableTokens);
            out.put("run_budget_model_calls", d.modelCalls);
            out.put("run_budget_warning_tokens", config.warningTokens);
            out.put("run_budget_finalization_tokens", config.finalizationTokens);
            out.put("run_budget_hard_tokens", config.hardTokens);
            out.put("run_budget_warning_model_calls", config.warningModelCalls);
            out.put("run_budget_finalization_model_calls", config.finalizationModelCalls);
            out.put("run_budget_hard_model_calls", config.hardModelCalls);
            return out;
        }
    }

    /** 连续多轮发起相同工具调用时停止，防止 Agent 原地打转。 */
    public static class RepeatedToolCallGuard {
        private final int limit;
        private String lastSignature;
        private int count;

        public RepeatedToolCallGuard() {
            this(3);
        }

        public RepeatedToolCallGuard(int limit) {
            this.limit = limit;
        }

        public void observe(List<Map<String, Object>> calls) {
            List<Map<String, Object>> normalized = new ArrayList<>();
            for (Map<String, Object> call : calls) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("name", call.get("name") == null ? "" : String.valueOf(call.get("name")));
                Object args = call.get("arguments");
                item.put("arguments", args instanceof Map ? args : new LinkedHashMap<>());
                normalized.add(item);
            }
            String encoded = Json.dumps(sortKeysDeep(normalized));
            String signature = sha256Hex(encoded);
            if (signature.equals(lastSignature)) {
                count += 1;
            } else {
                lastSignature = signature;
                count = 1;
            }
            if (count >= limit) {
                List<String> names = new ArrayList<>();
                for (Map<String, Object> item : normalized) {
                    names.add(String.valueOf(item.get("name")));
                }
                String joined = names.isEmpty() ? "unknown" : String.join(", ", names);
                throw new RuntimePolicyError("Repeated tool call loop detected: " + joined, "repeated_tool_call");
            }
        }

        private static Object sortKeysDeep(Object value) {
            if (value instanceof Map<?, ?> m) {
                Map<String, Object> sorted = new TreeMap<>();
                for (Map.Entry<?, ?> e : m.entrySet()) {
                    sorted.put(String.valueOf(e.getKey()), sortKeysDeep(e.getValue()));
                }
                return sorted;
            }
            if (value instanceof List<?> list) {
                List<Object> out = new ArrayList<>();
                for (Object v : list) out.add(sortKeysDeep(v));
                return out;
            }
            return value;
        }
    }

    public static int intVal(Object value) {
        if (value == null) return 0;
        if (value instanceof Number n) return n.intValue();
        try {
            return (int) Double.parseDouble(String.valueOf(value));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public static String sha256Hex(String text) {
        return sha256Hex(text.getBytes(StandardCharsets.UTF_8));
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(data);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
