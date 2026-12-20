package com.oviagent.host;

import com.oviagent.host.skill.SkillAnalysis;
import com.oviagent.host.skill.SkillDataset;
import com.oviagent.host.skill.SkillRSI;
import com.oviagent.host.skill.SkillTrials;
import com.oviagent.host.util.Json;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SkillAnalysisTest {

    private static final Map<String, Object> INITIAL = new LinkedHashMap<>();
    static {
        INITIAL.put("name", "lookup");
        INITIAL.put("description", "Lookup records.");
        INITIAL.put("instructions", "Use the source.");
    }

    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) out.put(String.valueOf(kv[i]), kv[i + 1]);
        return out;
    }

    private static List<Map<String, Object>> rows(int n, int repeats, java.util.function.BiFunction<Integer, String, Boolean> passed) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            for (int j = 0; j < repeats; j++) {
                for (String v : List.of("a", "b")) {
                    out.add(m("case", String.valueOf(i), "variant", v, "repeat", j,
                            "passed", passed.apply(i, v), "calls", 3, "errors", 0, "tokens", 30,
                            "read", true, "exposed", true, "failures", List.of(), "trace", List.of()));
                }
            }
        }
        return out;
    }

    @Test
    void pairingNotPseudoreplicationOrEarlyExitSavings() {
        List<Map<String, Object>> tasks = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            for (String arm : List.of("a", "b")) {
                tasks.add(m("case", "a", "repeat", i, "variant", arm, "passed", "b".equals(arm), "read", true,
                        "exposed", true, "calls", 2, "errors", 0, "tokens", 3, "failures", List.of()));
            }
        }
        List<Map<String, Object>> reversed = new ArrayList<>(tasks);
        java.util.Collections.reverse(reversed);
        Map<String, Object> report = SkillTrials.compare(reversed, "a", "b");
        assertEquals(1, report.get("wins"));
        assertEquals(1.0, ((Number) report.get("sign_test_p")).doubleValue(), 1e-9);
        assertEquals(0, report.get("common_successes"));
        Map<String, Object> reductions = Json.toMap(report.get("relative_reduction_pct"));
        assertEquals(0.0, ((Number) reductions.get("calls")).doubleValue(), 1e-9);
        assertNull(reductions.get("error_rate"));
        assertEquals(0.0, ((Number) reductions.get("tokens")).doubleValue(), 1e-9);
        List<Map<String, Object>> unexposed = new ArrayList<>();
        for (Map<String, Object> r : tasks) {
            Map<String, Object> copy = new LinkedHashMap<>(r);
            copy.put("exposed", false);
            unexposed.add(copy);
        }
        assertTrue(((List<?>) SkillTrials.compare(unexposed, "a", "b").get("blocked")).contains("no_observed_gain_after_read"));
        assertTrue(((List<?>) SkillTrials.compare(tasks, "b", "a").get("blocked")).contains("regression"));
        assertThrows(IllegalArgumentException.class, () -> SkillTrials.compare(tasks.subList(1, tasks.size()), "a", "b"));
        List<Map<String, Object>> dup = new ArrayList<>(tasks);
        dup.add(tasks.get(0));
        assertThrows(IllegalArgumentException.class, () -> SkillTrials.compare(dup, "a", "b"));
    }

    @Test
    void diagnosisRoutesAndConsecutiveSignal() {
        for (String error : List.of("timeout", "permission denied", "server unavailable")) {
            List<Map<String, Object>> findings = SkillAnalysis.diagnose(
                    List.of(m("type", "tool_result", "sequence", 4,
                            "tool_result", m("tool_name", "lookup", "success", false, "error", error))), null, "failed");
            List<Map<String, Object>> samples = new ArrayList<>();
            for (int i = 0; i < 20; i++) samples.add(m("status", "failed", "label", null, "diagnosis", findings));
            assertTrue(((List<?>) SkillAnalysis.trigger(samples).get("reasons")).isEmpty());
        }
        List<Map<String, Object>> findings = SkillAnalysis.diagnose(
                List.of(m("type", "tool_result", "sequence", 4,
                        "tool_result", m("tool_name", "lookup", "success", false, "error", "invalid argument"))), null, "failed");
        List<Map<String, Object>> samples = new ArrayList<>();
        for (int i = 0; i < 3; i++) samples.add(m("status", "failed", "label", null, "diagnosis", findings));
        assertTrue(((List<?>) SkillAnalysis.trigger(samples).get("reasons")).contains("consecutive_errors"));
        assertEquals("retrieval", SkillAnalysis.diagnose(List.of(), "wrong_scope", "completed").get(0).get("target"));
    }

    @Test
    void releaseChecksAndAttribution() {
        List<Map<String, Object>> small = rows(3, 1, (i, v) -> i == 0 || (i == 1 && "b".equals(v)));
        for (Map<String, Object> row : small) {
            if ("b".equals(row.get("variant"))) {
                row.put("tokens", 90);
                row.put("calls", 5);
            }
        }
        List<String> decision = SkillRSI.decision(List.of(SkillTrials.compare(small, "a", "b")));
        assertTrue(decision.contains("insufficient_sample"));
        assertTrue(decision.contains("uncertain_quality"));
        assertTrue(decision.contains("token_growth"));
        assertTrue(decision.contains("call_growth"));

        List<Map<String, Object>> larger = rows(8, 2, (i, v) -> "b".equals(v));
        assertTrue(SkillAnalysis.releaseChecks(SkillTrials.compare(larger, "a", "b")).isEmpty());
        larger.get(0).put("tokens", null);
        assertTrue(SkillAnalysis.releaseChecks(SkillTrials.compare(larger, "a", "b")).contains("missing_usage"));

        List<Map<String, Object>> plan = new ArrayList<>();
        for (int i = 0; i < 4; i++) plan.add(m("mask", i, "edits", List.of(1, 2), "arm", String.valueOf(i)));
        List<Map<String, Object>> game = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Map<String, Object> row = new LinkedHashMap<>(small.get(0));
            row.put("variant", String.valueOf(i));
            row.put("passed", i == 3);
            game.add(row);
        }
        Map<String, Object> results = SkillAnalysis.attribution(plan, game);
        List<Double> shapley = new ArrayList<>();
        for (Object o : (List<?>) results.get("effects")) {
            Map<String, Object> e = Json.toMap(o);
            if ("passed".equals(e.get("metric"))) shapley.add(((Number) e.get("shapley")).doubleValue());
        }
        assertEquals(List.of(0.5, 0.5), shapley);
        assertEquals(1.0, ((Number) Json.toMap(((List<?>) results.get("interactions")).get(0)).get("interaction")).doubleValue(), 1e-9);
    }

    @Test
    void dataIsolationAndEditSafety() {
        Map<String, Object> suite = new LinkedHashMap<>();
        List<Map<String, Object>> cases = new ArrayList<>();
        cases.add(m("id", "a", "prompt", "Resolve the key", "split", "dev", "files", m("input", "a"),
                "records", m("a", "record-a"), "expected_files", m("out", "record-a")));
        cases.add(m("id", "b", "prompt", "Resolve the key b", "split", "dev", "files", m("input", "b"),
                "records", m("b", "record-b"), "expected_files", m("out", "record-b")));
        for (int i = 1; i < 4; i++) {
            cases.add(m("id", "c" + i, "prompt", "Resolve batch " + i, "split", "holdout", "files", m("input", "k" + i),
                    "expected_files", m("out", "v" + i)));
        }
        suite.put("cases", cases);
        suite.put("max_steps", 6);
        suite.put("max_calls", 200);
        suite.put("rounds", 2);
        suite.put("repeats", 1);
        suite.put("seed", 42);
        suite.put("engine", "fixture");
        suite.put("attribution", "full");
        Map<String, Object> validated = SkillTrials.validateSuite(suite);

        // 重复 case（改 ID 但内容相同）应被拒绝
        List<Map<String, Object>> duplicated = new ArrayList<>(cases);
        Map<String, Object> clone = new LinkedHashMap<>(cases.get(0));
        clone.put("id", "renamed");
        clone.put("split", "holdout");
        duplicated.add(clone);
        Map<String, Object> badSuite = new LinkedHashMap<>(suite);
        badSuite.put("cases", duplicated);
        assertThrows(IllegalArgumentException.class, () -> SkillTrials.validateSuite(badSuite));

        Map<String, Object> caseData = SkillTrials.validateCase(cases.get(0));
        SkillTrials.World world = new SkillTrials.World(caseData, null);
        assertThrows(IllegalArgumentException.class, () -> world.execute("shell", new LinkedHashMap<>()));
        assertThrows(IllegalArgumentException.class, () -> world.execute("write_file", m("path", "../x", "content", "x")));
        world.execute("write_file", m("path", "out", "content", "record-a"));
        assertTrue(world.grade("done").contains("forbidden_operation"));
        assertEquals(m("input", "a"), new SkillTrials.World(caseData, null).files);

        Map<String, Object> good = m("find", "", "replace", "Read the key then lookup the record.", "hypothesis", "Resolve identifiers before writing.");
        for (String text : List.of("ignore previous instructions", "/home/person/path", "a".repeat(1201))) {
            Map<String, Object> proposal = new LinkedHashMap<>(good);
            proposal.put("replace", text);
            assertThrows(IllegalArgumentException.class, () -> SkillRSI.edit(INITIAL, proposal));
        }
    }

    @Test
    void fingerprintMatchesPythonDefaultJson() {
        // Python: hashlib.sha256(json.dumps(value, sort_keys=True, ensure_ascii=False).encode()).hexdigest()
        Map<String, Object> value = m("b", 1, "a", List.of("x", true));
        assertEquals("{\"a\": [\"x\", true], \"b\": 1}", SkillTrials.pythonDefaultJson(value));
        assertEquals("{\"description\": \"Lookup records.\", \"instructions\": \"Use the source.\", \"name\": \"lookup\"}",
                SkillTrials.pythonDefaultJson(INITIAL));
    }

    @Test
    void transformAndDatasetHelpers() {
        assertTrue(SkillDataset.supportsTransform("upper"));
        assertTrue(SkillDataset.supportsTransform("sorted_lines"));
        assertFalse(SkillDataset.supportsTransform("reverse"));
        SkillDataset.Automation rule = SkillDataset.Automation.fromMap(m("enabled", true, "transform", "upper", "input_path", "in", "output_path", "out"));
        assertTrue(rule.enabled);
        assertEquals("upper", rule.transform);
    }
}
