package com.oviagent.host.core;

import com.oviagent.host.util.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 与 Python {@code ovi_agent.run_insights} 对齐：根据持久化事件汇总 Run 用量。 */
public final class RunInsights {

    public static final String[] USAGE_FIELDS = {"input_tokens", "output_tokens", "total_tokens"};
    public static final String[] CACHE_FIELDS = {
            "cached_input_tokens", "uncached_input_tokens", "cache_read_input_tokens", "cache_write_input_tokens"
    };
    public static final String[] AUXILIARY_ROLES = {"context_summary", "memory_reflection", "memory_maintenance", "skill_learning"};

    private RunInsights() {}

    private static Map<String, Object> emptyUsage() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("input_tokens", 0);
        out.put("output_tokens", 0);
        out.put("total_tokens", 0);
        out.put("model_calls", 0);
        for (String field : CACHE_FIELDS) out.put(field, null);
        return out;
    }

    private static Map<String, Object> aggregate(List<Map<String, Object>> rawUsages) {
        Map<String, Object> total = emptyUsage();
        total.put("model_calls", rawUsages.size());
        for (Map<String, Object> raw : rawUsages) {
            for (String field : USAGE_FIELDS) {
                int value = RuntimePolicy.intVal(raw.get(field));
                if ("total_tokens".equals(field) && value == 0) {
                    value = RuntimePolicy.intVal(raw.get("input_tokens")) + RuntimePolicy.intVal(raw.get("output_tokens"));
                }
                total.put(field, RuntimePolicy.intVal(total.get(field)) + value);
            }
        }
        for (String field : CACHE_FIELDS) {
            if (!rawUsages.isEmpty()) {
                boolean all = true;
                int sum = 0;
                for (Map<String, Object> raw : rawUsages) {
                    if (raw.get(field) == null) { all = false; break; }
                    sum += RuntimePolicy.intVal(raw.get(field));
                }
                if (all) total.put(field, sum);
            }
        }
        return total;
    }

    public static Map<String, Object> summarizeRunUsage(List<Map<String, Object>> events, RuntimePolicy.RunBudget budget) {
        Map<String, List<Map<String, Object>>> auxiliaryCalls = new LinkedHashMap<>();
        for (String role : AUXILIARY_ROLES) auxiliaryCalls.put(role, new ArrayList<>());
        Map<Integer, Map<String, Object>> mainByStep = new LinkedHashMap<>();
        Map<String, Object> inheritedUsage = new LinkedHashMap<>();
        int inheritedModelCalls = 0;
        for (Map<String, Object> event : events) {
            String type = String.valueOf(event.getOrDefault("type", ""));
            if ("run_recovered".equals(type)) {
                Map<String, Object> iu = Json.toMap(event.get("inherited_usage"));
                inheritedUsage = iu;
                inheritedModelCalls = RuntimePolicy.intVal(event.get("inherited_model_calls"));
            } else if ("assistant_message".equals(type) && event.get("usage") instanceof Map<?, ?>) {
                mainByStep.put(RuntimePolicy.intVal(event.get("step")), Json.toMap(event.get("usage")));
            } else if ("run_budget_exceeded".equals(type) && event.get("usage") instanceof Map<?, ?>) {
                mainByStep.putIfAbsent(RuntimePolicy.intVal(event.get("step")), Json.toMap(event.get("usage")));
            } else if ("auxiliary_model_completed".equals(type) && event.get("usage") instanceof Map<?, ?>) {
                String role = String.valueOf(event.get("role"));
                if (auxiliaryCalls.containsKey(role)) auxiliaryCalls.get(role).add(Json.toMap(event.get("usage")));
            }
        }
        Map<String, Object> main = aggregate(new ArrayList<>(mainByStep.values()));
        Map<String, Object> auxiliary = new LinkedHashMap<>();
        for (Map.Entry<String, List<Map<String, Object>>> e : auxiliaryCalls.entrySet()) {
            auxiliary.put(e.getKey(), aggregate(e.getValue()));
        }
        List<Map<String, Object>> providerRaw = new ArrayList<>(mainByStep.values());
        for (List<Map<String, Object>> calls : auxiliaryCalls.values()) providerRaw.addAll(calls);
        Map<String, Object> providerTotal = aggregate(providerRaw);

        Map<String, Object> budgetUsage = new LinkedHashMap<>();
        for (String field : USAGE_FIELDS) {
            budgetUsage.put(field, RuntimePolicy.intVal(main.get(field)) + RuntimePolicy.intVal(inheritedUsage.get(field)));
        }
        RuntimePolicy.BudgetDecision decision = budget.evaluate(budgetUsage,
                RuntimePolicy.intVal(main.get("model_calls")) + inheritedModelCalls);
        Map<String, Object> budgetInfo = budget.eventFields(decision);
        for (Map<String, Object> event : events) {
            String type = String.valueOf(event.getOrDefault("type", ""));
            if ("run_budget_warning".equals(type) || "run_budget_finalizing".equals(type) || "run_budget_exceeded".equals(type)) {
                for (String key : new ArrayList<>(budgetInfo.keySet())) {
                    if (event.containsKey(key)) budgetInfo.put(key, event.get(key));
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("main_agent", main);
        out.putAll(auxiliary);
        out.put("provider_total", providerTotal);
        out.put("budget", budgetInfo);
        return out;
    }
}
