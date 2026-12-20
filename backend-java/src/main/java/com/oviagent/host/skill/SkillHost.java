package com.oviagent.host.skill;

import com.oviagent.host.OviAgentProperties;
import com.oviagent.host.agent.ComputerClient;
import com.oviagent.host.agent.McpManager;
import com.oviagent.host.database.Database;

import java.util.List;
import java.util.Map;

/** RSI 对 Host 的最小依赖面（由 Application 实现），避免包间循环依赖。 */
public interface SkillHost {

    OviAgentProperties settings();

    Database db();

    SkillLearningService skillLearning();

    List<Map<String, Object>> skills();

    /** 解析 SKILL.md：返回 {@code {metadata: Map, instructions: String}}。 */
    Map<String, Object> parseSkillDocument(String content);

    /** 安装 Skill；experiment / restored 为 null 表示普通安装。 */
    Map<String, Object> installSkill(Map<String, Object> params, Map<String, Object> experiment, Map<String, Object> restored);

    Map<String, Object> restoreVersion(Map<String, Object> params);

    Map<String, Object> setSkillEnabled(Map<String, Object> params);

    Map<String, Object> activeModelConfig();

    McpManager mcpManager();

    ComputerClient computerClient();

    /**
     * 在真实 Application 上以 trial 执行器跑一次 Run（对应 Python skill_runtime.run_local）。
     * 返回 {@code {answer, trace, read_step, informed, stop_reason, checkpoint, failed}}。
     */
    Map<String, Object> runTrialRun(Map<String, Object> payload, SkillTrialRunner session, SkillRuntime.RestrictedExecutor executor);

    void trackBackground(Runnable task);
}
