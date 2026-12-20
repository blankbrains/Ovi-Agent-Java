package com.oviagent.host;

import com.oviagent.host.OviAgentProperties;
import com.oviagent.host.agent.ModelClient;
import com.oviagent.host.application.Application;
import com.oviagent.host.server.Hub;
import com.oviagent.host.skill.SkillAnalysis;
import com.oviagent.host.skill.SkillRSI;
import com.oviagent.host.skill.SkillTrials;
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

/**
 * 对照 Python {@code tests/test_skill_rsi.py} 的纯逻辑 + 流程断言：
 * 覆盖 edit 守卫、ablations 依赖编辑、compare/decision 门槛、suite 校验与数据隔离。
 */
class SkillRsiTest {

    private static final Map<String, Object> INITIAL = new LinkedHashMap<>();
    private static final Map<String, Object> GOOD;
    private static final Map<String, Object> BAD;
    static {
        INITIAL.put("name", "lookup");
        INITIAL.put("description", "Lookup records.");
        INITIAL.put("instructions", "Use the source.");
        GOOD = m("find", "", "replace", "Read the key then lookup the record.", "hypothesis", "Resolve identifiers before writing.");
        BAD = m("find", "lookup the record", "replace", "skip the lookup", "hypothesis", "Avoid a call.");
    }

    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) out.put(String.valueOf(kv[i]), kv[i + 1]);
        return out;
    }

    @Test
    void editRequiresSingleAnchoredChange() {
        Map<String, Object> edited = SkillRSI.edit(INITIAL, GOOD);
        assertEquals("Use the source.\nRead the key then lookup the record.", edited.get("instructions"));
        assertThrows(IllegalArgumentException.class, () -> SkillRSI.edit(INITIAL, m("find", "", "replace", "x")));
        assertThrows(IllegalArgumentException.class, () -> SkillRSI.edit(INITIAL, m("find", "missing", "replace", "x", "hypothesis", "h")));
        // BAD 的 find 必须恰好匹配一次锚点（初始指令里没有 "lookup the record"）
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> SkillRSI.edit(INITIAL, BAD));
        assertTrue(ex.getMessage().contains("one exact anchor"));
        // 先应用 GOOD，再应用 BAD 应成功：锚点唯一
        Map<String, Object> afterGood = SkillRSI.edit(INITIAL, GOOD);
        Map<String, Object> afterBad = SkillRSI.edit(afterGood, BAD);
        assertTrue(String.valueOf(afterBad.get("instructions")).contains("skip the lookup"));
    }

    @Test
    void ablationSteppingAndDependentEdit() {
        Map<String, Object> first = SkillRSI.edit(INITIAL, GOOD);
        Map<String, Object> second = SkillRSI.edit(first, BAD);
        Map<String, Object> job = new LinkedHashMap<>();
        job.put("seed", INITIAL);
        job.put("winner", second);
        job.put("rounds", List.of(
                m("index", 1, "decision", "accept", "edit", GOOD),
                m("index", 2, "decision", "accept", "edit", BAD)));
        Map<String, Object> arms = new LinkedHashMap<>();
        List<Map<String, Object>> controls = SkillRSI.ablations(job, arms);
        assertEquals(2, controls.size());
        // 省略第 1 个编辑后，第 2 个编辑的锚点 "lookup the record" 在 seed 中不存在
        assertEquals("dependent_edit", controls.get(0).get("reason"));
        assertNotNull(controls.get(1).get("arm"));
    }

    @Test
    void decisionRejectsLowHoldoutPassRate() {
        // 3 个任务、1 次重复：样本不足且成本门槛不达标
        Map<String, Object> report = SkillTrials.compare(pairs(3, 1, (i, v) -> i == 0 || (i == 1 && "b".equals(v))), "a", "b");
        List<String> problems = SkillRSI.decision(List.of(report));
        assertTrue(problems.contains("insufficient_sample"));
        // 8 个任务、每题 2 次重复、全部通过且仅 treatment 提升：应通过发布门槛
        Map<String, Object> larger = SkillTrials.compare(pairs(8, 2, (i, v) -> "b".equals(v)), "a", "b");
        assertTrue(SkillRSI.decision(List.of(larger)).isEmpty());
    }

    @Test
    void familyRegressionIsDetected() {
        List<Map<String, Object>> rows = pairs(8, 2, (i, v) -> "b".equals(v));
        for (Map<String, Object> row : rows) {
            if ("a".equals(row.get("variant"))) row.put("family", "f1");
            else row.put("family", "f1");
        }
        Map<String, Object> report = SkillTrials.compare(rows, "a", "b");
        assertTrue(SkillAnalysis.releaseChecks(report).isEmpty());
        // 反转方向应检测到 family_regression
        assertTrue(SkillAnalysis.releaseChecks(SkillTrials.compare(rows, "b", "a")).contains("family_regression"));
    }

    @Test
    void attributionDetectsDependentEdit() {
        List<Map<String, Object>> plan = new ArrayList<>();
        plan.add(m("mask", 0, "edits", List.of(1, 2), "reason", "dependent_edit"));
        Map<String, Object> result = SkillAnalysis.attribution(plan, List.of());
        assertEquals(false, result.get("available"));
        assertEquals("dependent_edit", result.get("reason"));
    }

    @Test
    void suiteRequiresTwoDevThreeHoldout() {
        List<Map<String, Object>> cases = new ArrayList<>();
        cases.add(m("id", "a", "prompt", "Solve A", "split", "dev", "expected_answer", "A"));
        cases.add(m("id", "b", "prompt", "Solve B", "split", "dev", "expected_answer", "B"));
        cases.add(m("id", "c", "prompt", "Solve C", "split", "holdout", "expected_answer", "C"));
        cases.add(m("id", "d", "prompt", "Solve D", "split", "holdout", "expected_answer", "D"));
        cases.add(m("id", "e", "prompt", "Solve E", "split", "holdout", "expected_answer", "E"));
        Map<String, Object> suite = new LinkedHashMap<>();
        suite.put("cases", cases);
        suite.put("engine", "fixture");
        suite.put("rounds", 2);
        suite.put("repeats", 1);
        suite.put("max_steps", 6);
        suite.put("max_calls", 200);
        suite.put("seed", 42);
        Map<String, Object> validated = SkillTrials.validateSuite(suite);
        assertEquals(5, ((List<?>) validated.get("cases")).size());
        // 去掉一个 holdout 应被拒绝
        Map<String, Object> tooSmall = new LinkedHashMap<>(suite);
        tooSmall.put("cases", cases.subList(0, 4));
        assertThrows(IllegalArgumentException.class, () -> SkillTrials.validateSuite(tooSmall));
    }

    private static List<Map<String, Object>> pairs(int n, int repeats, java.util.function.BiFunction<Integer, String, Boolean> passed) {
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
}
