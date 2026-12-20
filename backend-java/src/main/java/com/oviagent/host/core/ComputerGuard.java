package com.oviagent.host.core;

import com.oviagent.host.util.Json;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/** 与 Python {@code ovi_agent.computer_guard} 对齐：连续失败或画面不变时停止桌面自动化。 */
public class ComputerGuard {

    private static class RunState {
        String lastFailure;
        int repeatedFailures;
        String lastObservation;
        int unchangedAfterActions;
        boolean actionSinceObserve;
    }

    private final int failureLimit;
    private final int stagnationLimit;
    private final Map<String, RunState> states = new ConcurrentHashMap<>();

    public ComputerGuard() {
        this(3, 3);
    }

    public ComputerGuard(int failureLimit, int stagnationLimit) {
        this.failureLimit = failureLimit;
        this.stagnationLimit = stagnationLimit;
    }

    public void record(String runId, String toolName, boolean success, String output, String error) {
        if (toolName == null || !toolName.startsWith("computer_")) return;
        RunState state = states.computeIfAbsent(runId, k -> new RunState());
        if (!success) {
            String code = failureCode(error);
            state.repeatedFailures = code.equals(state.lastFailure) ? state.repeatedFailures + 1 : 1;
            state.lastFailure = code;
            if (state.repeatedFailures >= failureLimit) {
                throw new RuntimePolicy.RuntimePolicyError(
                        "Computer actions halted after repeated " + code + " failures; observe or change strategy.",
                        "computer_stagnation");
            }
            return;
        }
        state.lastFailure = null;
        state.repeatedFailures = 0;
        if (!"computer_observe".equals(toolName)) {
            state.actionSinceObserve = true;
            return;
        }
        String fingerprint = observationFingerprint(output);
        // 只有执行动作后画面仍相同才算停滞；连续观察本身不计入。
        if (state.actionSinceObserve && fingerprint != null && fingerprint.equals(state.lastObservation)) {
            state.unchangedAfterActions += 1;
        } else {
            state.unchangedAfterActions = 0;
        }
        state.actionSinceObserve = false;
        state.lastObservation = fingerprint;
        if (state.unchangedAfterActions >= stagnationLimit) {
            throw new RuntimePolicy.RuntimePolicyError(
                    "Computer actions halted because fresh observations did not change.",
                    "computer_stagnation");
        }
    }

    public void clear(String runId) {
        states.remove(runId);
    }

    private static String failureCode(String error) {
        String value = (error == null || error.isEmpty() ? "computer_error" : error);
        int idx = value.indexOf(':');
        if (idx >= 0) value = value.substring(0, idx);
        value = value.trim().toLowerCase();
        return value.isEmpty() ? "computer_error" : value;
    }

    private static String observationFingerprint(String raw) {
        try {
            Map<String, Object> payload = Json.toMap(Json.loads(raw, null));
            Map<String, Object> stable = new TreeMap<>();
            // Fingerprint structured UI state; screenshot metadata and timestamps
            // must not count as progress when the controls remain unchanged.
            stable.put("active_app", payload.get("active_app"));
            stable.put("windows", payload.get("windows"));
            stable.put("elements", payload.get("elements"));
            return RuntimePolicy.sha256Hex(Json.dumps(stable));
        } catch (Exception e) {
            return null;
        }
    }
}
