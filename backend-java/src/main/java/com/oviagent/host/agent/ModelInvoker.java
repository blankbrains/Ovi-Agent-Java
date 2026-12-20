package com.oviagent.host.agent;

import java.util.List;
import java.util.Map;

/** 模型调用边界：ModelClient 与 RSI 试跑 Session 都实现它，便于 _execute_run 复用。 */
public interface ModelInvoker {

    ModelClient.ModelReply complete(List<Map<String, Object>> messages, List<Map<String, Object>> extraTools,
                                    List<Map<String, Object>> baseTools,
                                    ModelClient.DeltaSink onTextDelta, ModelClient.DeltaSink onReasoningDelta);
}
