package com.oviagent.host.skill;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** 与 Python {@code ovi_agent.skill_analysis} 对齐：bootstrap CI、符号检验、Shapley 归因与诊断。 */
public final class SkillAnalysis {

    public static final Map<String, Object> POLICY = new LinkedHashMap<>();

    static {
        POLICY.put("min_tasks", 8);
        POLICY.put("min_repeats", 2);
        POLICY.put("alpha", 0.05);
        POLICY.put("max_token_ratio", 1.25);
        POLICY.put("max_call_ratio", 1.25);
    }

    private SkillAnalysis() {}

    public static double[] interval(List<Double> values) {
        Random rng = new Random(3449);
        int n = values.size();
        double[] draws = new double[1000];
        for (int i = 0; i < 1000; i++) {
            double sum = 0;
            for (int j = 0; j < n; j++) sum += values.get(rng.nextInt(n));
            draws[i] = sum / n;
        }
        java.util.Arrays.sort(draws);
        return new double[]{draws[24], draws[974]};
    }

    public static Map<String, Object> evidence(List<Double> values) {
        int wins = 0, losses = 0;
        double sum = 0;
        for (double v : values) {
            if (v > 0) wins++;
            else if (v < 0) losses++;
            sum += v;
        }
        int n = wins + losses;
        double p;
        if (n == 0) {
            p = 1.0;
        } else {
            long comb = 0;
            for (int i = 0; i <= Math.min(wins, losses); i++) comb += binomial(n, i);
            p = Math.min(1.0, 2.0 * comb / Math.pow(2, n));
        }
        double[] ci = interval(values);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mean", values.isEmpty() ? 0.0 : sum / values.size());
        out.put("ci95", List.of(ci[0], ci[1]));
        out.put("p", p);
        out.put("wins", wins);
        out.put("losses", losses);
        return out;
    }

    public static long binomial(int n, int k) {
        if (k < 0 || k > n) return 0;
        k = Math.min(k, n - k);
        long result = 1;
        for (int i = 1; i <= k; i++) {
            result = result * (n - k + i) / i;
        }
        return result;
    }

    /** LCS-based opcode alignment of two tool traces（对应 difflib.SequenceMatcher）。 */
    public static List<Map<String, Object>> aligned(Map<String, Object> x, Map<String, Object> y) {
        List<List<String>> a = sequence(x), b = sequence(y);
        int n = a.size(), m = b.size();
        int[][] lcs = new int[n + 1][m + 1];
        for (int i = n - 1; i >= 0; i--) {
            for (int j = m - 1; j >= 0; j--) {
                lcs[i][j] = a.get(i).equals(b.get(j)) ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }
        List<Map<String, Object>> out = new ArrayList<>();
        int i = 0, j = 0;
        while (i < n || j < m) {
            if (i < n && j < m && a.get(i).equals(b.get(j))) {
                i++;
                j++;
            } else {
                int i0 = i, j0 = j;
                while (i < n && (j >= m || lcs[i + 1][j] >= lcs[i][j + 1])) i++;
                while (j < m) j++;
                Map<String, Object> op = new LinkedHashMap<>();
                op.put("before_step_index", i0);
                op.put("after_step_index", j0);
                op.put("removed", new ArrayList<>(a.subList(i0, i)));
                op.put("added", new ArrayList<>(b.subList(j0, j)));
                out.add(op);
            }
        }
        return out;
    }

    private static List<List<String>> sequence(Map<String, Object> row) {
        List<List<String>> out = new ArrayList<>();
        Object trace = row.get("trace");
        if (trace instanceof List<?> l) {
            for (Object o : l) {
                if (o instanceof Map<?, ?> t) {
                    out.add(List.of(String.valueOf(t.get("tool")), String.valueOf(t.get("ok"))));
                }
            }
        }
        return out;
    }

    public static Map<String, Object> statistics(List<Map<String, Object>> pairs) {
        Map<String, List<Map<String, Object>>> grouped = new LinkedHashMap<>();
        for (Map<String, Object> pair : pairs) {
            grouped.computeIfAbsent(String.valueOf(pair.get("case")), k -> new ArrayList<>()).add(pair);
        }
        List<Double> quality = new ArrayList<>(), calls = new ArrayList<>(), errors = new ArrayList<>();
        for (List<Map<String, Object>> group : grouped.values()) {
            // Do not give credit to successes without prior exposure. Retain all regressions.
            double q = 0;
            for (Map<String, Object> p : group) {
                double delta = num(p.get("delta"));
                boolean exposed = Boolean.TRUE.equals(p.get("exposed"));
                q += exposed || delta < 0 ? delta : 0;
            }
            quality.add(q / group.size());
            boolean allPassExposed = true;
            for (Map<String, Object> p : group) {
                if (!Boolean.TRUE.equals(p.get("both_pass")) || !Boolean.TRUE.equals(p.get("exposed"))) {
                    allPassExposed = false;
                    break;
                }
            }
            if (allPassExposed) {
                double c = 0, e = 0;
                for (Map<String, Object> p : group) {
                    c -= num(p.get("calls_delta"));
                    e -= num(p.get("errors_delta"));
                }
                calls.add(c / group.size());
                errors.add(e / group.size());
            }
        }
        List<Double> paired = new ArrayList<>();
        for (List<Map<String, Object>> group : grouped.values()) {
            double sum = 0;
            for (Map<String, Object> p : group) sum += num(p.get("delta"));
            paired.add(sum / group.size());
        }
        int minRepeats = Integer.MAX_VALUE;
        for (List<Map<String, Object>> group : grouped.values()) minRepeats = Math.min(minRepeats, group.size());
        if (grouped.isEmpty()) minRepeats = 0;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("tasks", grouped.size());
        out.put("min_repeats", minRepeats);
        out.put("exposed_quality", evidence(quality));
        out.put("paired_quality", evidence(paired));
        out.put("cost_tasks", calls.size());
        out.put("saved_calls", calls.isEmpty() ? null : evidence(calls));
        out.put("saved_errors", errors.isEmpty() ? null : evidence(errors));
        return out;
    }

    @SuppressWarnings("unchecked")
    public static List<String> releaseChecks(Map<String, Object> report) {
        Map<String, Object> stats = (Map<String, Object>) report.get("statistics");
        List<String> reasons = new ArrayList<>();
        int tasks = numInt(stats.get("tasks"));
        int minRepeats = numInt(stats.get("min_repeats"));
        if (tasks < 8 || minRepeats < 2) reasons.add("insufficient_sample");
        Map<String, Object> quality = (Map<String, Object>) stats.get("exposed_quality");
        if (numInt(report.get("wins")) > 0) {
            if (num(quality.get("p")) > 0.05) reasons.add("uncertain_quality");
            else {
                List<Number> ci = (List<Number>) quality.get("ci95");
                if (ci == null || ci.isEmpty() || ci.get(0).doubleValue() <= 0) reasons.add("uncertain_quality");
            }
        } else {
            // Bonferroni adjustment for the two alternative efficiency endpoints.
            boolean ok = false;
            for (String key : List.of("saved_calls", "saved_errors")) {
                Object result = stats.get(key);
                if (result instanceof Map<?, ?> m) {
                    Map<String, Object> rm = (Map<String, Object>) m;
                    List<Number> ci = rm.get("ci95") instanceof List<?> l ? (List<Number>) l : null;
                    if (num(rm.get("p")) <= 0.05 / 2 && ci != null && !ci.isEmpty() && ci.get(0).doubleValue() > 0) ok = true;
                }
            }
            if (numInt(stats.get("cost_tasks")) < 8 || !ok) reasons.add("uncertain_cost");
        }
        List<Map<String, Object>> pairs = new ArrayList<>();
        pairs.add(Map.of("a", report.get("control"), "b", report.get("treatment")));
        Map<String, List<Map<String, Object>>> families = (Map<String, List<Map<String, Object>>>) report.get("by_family");
        if (families != null) {
            for (List<Map<String, Object>> group : families.values()) {
                pairs.add(Map.of("a", group.get(0), "b", group.get(1)));
            }
        }
        for (Map<String, Object> pair : pairs) {
            Map<String, Object> a = (Map<String, Object>) pair.get("a");
            Map<String, Object> b = (Map<String, Object>) pair.get("b");
            Object aTokens = a.get("tokens"), bTokens = b.get("tokens");
            if (aTokens == null || bTokens == null) reasons.add("missing_usage");
            else if (num(bTokens) > num(aTokens) * 1.25) reasons.add("token_growth");
            if (num(b.get("calls")) > num(a.get("calls")) * 1.25) reasons.add("call_growth");
            if (num(b.get("passed")) < num(a.get("passed"))) reasons.add("family_regression");
        }
        return new ArrayList<>(new LinkedHashSet<>(reasons));
    }

    public interface EditFn {
        Map<String, Object> edit(Map<String, Object> skill, Map<String, Object> proposal);
    }

    /** At most 32 subsets. Invalid anchored rewrites are explicit missing counterfactuals. */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> coalitionPlan(Map<String, Object> job, Map<String, Object> arms, EditFn edit) {
        List<Map<String, Object>> rounds = (List<Map<String, Object>>) job.get("rounds");
        List<Map<String, Object>> accepted = new ArrayList<>();
        for (Map<String, Object> r : rounds) if ("accept".equals(r.get("decision"))) accepted.add(r);
        List<Map<String, Object>> plan = new ArrayList<>();
        for (int mask = 0; mask < (1 << accepted.size()); mask++) {
            Map<String, Object> entry = new LinkedHashMap<>();
            List<Integer> edits = new ArrayList<>();
            List<Map<String, Object>> subset = new ArrayList<>();
            for (int i = 0; i < accepted.size(); i++) {
                if ((mask & (1 << i)) != 0) {
                    subset.add(accepted.get(i));
                    edits.add(numInt(accepted.get(i).get("index")));
                }
            }
            entry.put("mask", mask);
            entry.put("edits", edits);
            Map<String, Object> version = (Map<String, Object>) job.get("seed");
            try {
                for (Map<String, Object> row : subset) version = edit.edit(version, JsonCast.toMap(row.get("edit")));
            } catch (IllegalArgumentException e) {
                entry.put("reason", "dependent_edit");
            }
            if (!entry.containsKey("reason")) {
                String label = "subset-" + mask;
                for (Map.Entry<String, Object> arm : arms.entrySet()) {
                    if (arm.getValue() != null && arm.getValue().equals(version)) { label = arm.getKey(); break; }
                }
                arms.put(label, version);
                entry.put("arm", label);
            }
            plan.add(entry);
        }
        return plan;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> attribution(List<Map<String, Object>> plan, List<Map<String, Object>> rows) {
        for (Map<String, Object> entry : plan) {
            if (entry.containsKey("reason")) {
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("available", false);
                out.put("reason", "dependent_edit");
                return out;
            }
        }
        List<Integer> ids = (List<Integer>) plan.get(plan.size() - 1).get("edits");
        int n = ids.size();
        Map<String, Map<String, Map<String, Object>>> scores = new LinkedHashMap<>();
        for (Map<String, Object> r : rows) {
            scores.computeIfAbsent(String.valueOf(r.get("variant")), k -> new LinkedHashMap<>())
                    .put(r.get("case") + "|" + r.get("repeat"), r);
        }
        Map<Integer, Map<String, Map<String, Object>>> byMask = new LinkedHashMap<>();
        for (Map<String, Object> e : plan) {
            byMask.put(numInt(e.get("mask")), scores.get(String.valueOf(e.get("arm"))));
        }
        Map<String, Map<String, Object>> base = byMask.get(0);
        if (base == null || base.isEmpty()) throw new IllegalArgumentException("Incomplete attribution matrix");
        for (Map<String, Map<String, Object>> group : byMask.values()) {
            if (group == null || !group.keySet().equals(base.keySet())) throw new IllegalArgumentException("Incomplete attribution matrix");
        }
        List<Map<String, Object>> effects = new ArrayList<>(), interactions = new ArrayList<>();
        for (String metric : List.of("passed", "calls", "errors")) {
            Map<Integer, Double> values = new LinkedHashMap<>();
            for (Map.Entry<Integer, Map<String, Map<String, Object>>> e : byMask.entrySet()) {
                double sum = 0;
                for (Map<String, Object> row : e.getValue().values()) sum += num(row.get(metric));
                values.put(e.getKey(), sum / e.getValue().size());
            }
            for (int i = 0; i < n; i++) {
                int bit = 1 << i;
                double phi = 0;
                for (Map.Entry<Integer, Double> e : values.entrySet()) {
                    int m = e.getKey();
                    if ((m & bit) != 0) continue;
                    phi += (values.get(m | bit) - e.getValue()) / ((double) n * binomial(n - 1, Integer.bitCount(m)));
                }
                Map<String, Object> eff = new LinkedHashMap<>();
                eff.put("edit", ids.get(i));
                eff.put("metric", metric);
                eff.put("shapley", phi);
                effects.add(eff);
            }
            for (int i = 0; i < n; i++) {
                for (int j = i + 1; j < n; j++) {
                    int a = 1 << i, b = 1 << j;
                    double sum = 0;
                    int count = 0;
                    for (Map.Entry<Integer, Double> e : values.entrySet()) {
                        int m = e.getKey();
                        if ((m & (a | b)) != 0) continue;
                        sum += values.get(m | a | b) - values.get(m | a) - values.get(m | b) + e.getValue();
                        count++;
                    }
                    Map<String, Object> inter = new LinkedHashMap<>();
                    inter.put("edits", List.of(ids.get(i), ids.get(j)));
                    inter.put("metric", metric);
                    inter.put("interaction", count == 0 ? 0.0 : sum / count);
                    interactions.add(inter);
                }
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("available", true);
        out.put("effects", effects);
        out.put("interactions", interactions);
        return out;
    }

    /** Route hypotheses by observable evidence. Never treat infrastructure failures as training labels. */
    @SuppressWarnings("unchecked")
    public static List<Map<String, Object>> diagnose(List<Map<String, Object>> events, String label, String status) {
        List<Map<String, Object>> findings = new ArrayList<>();
        if ("wrong_scope".equals(label)) findings.add(finding("wrong_scope", "retrieval", null, null));
        if ("wrong_result".equals(label) || "unnecessary_calls".equals(label)) findings.add(finding(label, "instructions", null, null));
        if ("interrupted".equals(status) || "cancelled".equals(status)) findings.add(finding(status, "runtime", null, null));
        for (Map<String, Object> event : events) {
            Map<String, Object> r = event.get("tool_result") instanceof Map<?, ?> m ? JsonCast.toMap(m) : new LinkedHashMap<>();
            String type = String.valueOf(event.getOrDefault("type", ""));
            int sequence = numInt(event.get("sequence"));
            String toolName = r.get("tool_name") == null ? null : String.valueOf(r.get("tool_name"));
            if ("run_budget_exceeded".equals(type)) findings.add(finding("budget", "runtime", sequence, toolName));
            if ("context_prepared".equals(type)) {
                Map<String, Object> context = event.get("context") instanceof Map<?, ?> m ? JsonCast.toMap(m) : new LinkedHashMap<>();
                if (Boolean.TRUE.equals(context.get("compacted")) && "failed".equals(status)) {
                    findings.add(finding("context_compacted", "investigate", sequence, toolName));
                }
            }
            if (!"tool_result".equals(type)) continue;
            String output = r.get("output") == null ? "" : String.valueOf(r.get("output"));
            String err = r.get("error") == null ? "" : String.valueOf(r.get("error")).toLowerCase();
            if (output.startsWith("Denied by user") || containsAny(err, "denied", "forbidden", "permission")) {
                findings.add(finding("denied", "permissions", sequence, toolName));
            } else if (containsAny(err, "timeout", "unavailable", "uncertain", "network", "connection", "timed out")) {
                findings.add(finding("transport", "infrastructure", sequence, toolName));
            } else if (err.contains("not active")) {
                findings.add(finding("activation", "instructions", sequence, toolName));
            } else if (containsAny(err, "missing", "invalid", "parameter", "argument", "not found", "no such file", "cannot find")) {
                findings.add(finding("invalid_input", "instructions", sequence, toolName));
            } else if (Boolean.FALSE.equals(r.get("success")) || (output.startsWith("exit_code=") && !output.startsWith("exit_code=0\n"))) {
                findings.add(finding("unclassified_error", "investigate", sequence, toolName));
            }
        }
        if ("failed".equals(status) && findings.isEmpty()) findings.add(finding("unclassified_failure", "investigate", null, null));
        return findings;
    }

    private static Map<String, Object> finding(String category, String target, Integer sequence, String tool) {
        Map<String, Object> f = new LinkedHashMap<>();
        f.put("category", category);
        f.put("target", target);
        f.put("sequence", sequence);
        f.put("tool", tool);
        return f;
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String n : needles) if (haystack.contains(n)) return true;
        return false;
    }

    @SuppressWarnings("unchecked")
    public static Map<String, Object> trigger(List<Map<String, Object>> samples) {
        List<Map<String, Object>> recent = new ArrayList<>();
        for (Map<String, Object> s : samples) {
            if (List.of("failed", "completed").contains(String.valueOf(s.get("status"))) && recent.size() < 20) recent.add(s);
        }
        List<Set<String>> signals = new ArrayList<>();
        for (Map<String, Object> s : recent) {
            Set<String> cats = new TreeSet<>();
            if (s.get("diagnosis") instanceof List<?> l) {
                for (Object o : l) {
                    if (o instanceof Map<?, ?> d && "instructions".equals(d.get("target"))) {
                        cats.add(String.valueOf(d.get("category")));
                    }
                }
            }
            signals.add(cats);
        }
        List<String> reasons = new ArrayList<>();
        if (signals.size() >= 3) {
            Set<String> inter = new TreeSet<>(signals.get(0));
            inter.retainAll(signals.get(1));
            inter.retainAll(signals.get(2));
            if (!inter.isEmpty()) reasons.add("consecutive_errors");
        }
        if (signals.size() >= 10) {
            int nonEmpty = 0;
            for (Set<String> s : signals) if (!s.isEmpty()) nonEmpty++;
            if ((double) nonEmpty / signals.size() > 0.30) reasons.add("high_error_rate");
        }
        int negative = 0;
        for (Map<String, Object> s : recent) {
            if (List.of("wrong_result", "unnecessary_calls").contains(String.valueOf(s.get("label")))) negative++;
        }
        if (negative >= 2) reasons.add("negative_feedback");
        for (int i = 0; i < Math.min(3, signals.size()); i++) {
            if (signals.get(i).contains("schema_changed")) { reasons.add("schema_changed"); break; }
        }
        if (recent.size() >= 10) {
            double current = 0, previous = 0;
            for (int i = 0; i < 5; i++) current += num(recent.get(i).get("calls"));
            current /= 5;
            for (int i = 5; i < 10; i++) previous += num(recent.get(i).get("calls"));
            previous /= 5;
            boolean infraOrPerms = false;
            for (int i = 0; i < 5; i++) {
                if (recent.get(i).get("diagnosis") instanceof List<?> l) {
                    for (Object o : l) {
                        if (o instanceof Map<?, ?> d && List.of("infrastructure", "permissions").contains(String.valueOf(d.get("target")))) {
                            infraOrPerms = true;
                        }
                    }
                }
            }
            if (previous > 0 && current >= previous * 1.5 && current >= previous + 2 && !infraOrPerms) reasons.add("call_growth");
        }
        Map<String, Object> categories = new TreeMap<>();
        for (Set<String> s : signals) {
            for (String c : s) categories.merge(c, 1, (a, b) -> numInt(a) + numInt(b));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("reasons", reasons);
        out.put("window", recent.size());
        out.put("categories", categories);
        return out;
    }

    public static double num(Object v) {
        if (v == null) return 0.0;
        if (v instanceof Number n) return n.doubleValue();
        if (v instanceof Boolean b) return b ? 1.0 : 0.0;
        try {
            return Double.parseDouble(String.valueOf(v));
        } catch (NumberFormatException e) {
            return 0.0;
        }
    }

    public static int numInt(Object v) {
        return (int) num(v);
    }

    /** 小工具：在 skill 包内做安全的 Map 转换。 */
    public static final class JsonCast {
        private JsonCast() {}

        @SuppressWarnings("unchecked")
        public static Map<String, Object> toMap(Object value) {
            if (value instanceof Map<?, ?> m) return (Map<String, Object>) m;
            if (value == null) return new LinkedHashMap<>();
            return com.oviagent.host.util.Json.toMap(value);
        }
    }
}
