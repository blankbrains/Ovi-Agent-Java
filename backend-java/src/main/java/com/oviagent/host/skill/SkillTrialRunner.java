package com.oviagent.host.skill;

import com.oviagent.host.agent.ModelClient;

import java.util.List;
import java.util.Map;

/** runtime/docker 试跑时由宿主注入的模型边界（对应会话的 complete 调用）。 */
public interface SkillTrialRunner {

    ModelClient.ModelReply complete(List<Map<String, Object>> messages, List<Map<String, Object>> extraTools,
                                    List<Map<String, Object>> baseTools);
}
