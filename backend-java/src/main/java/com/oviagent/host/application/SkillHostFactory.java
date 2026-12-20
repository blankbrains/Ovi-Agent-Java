package com.oviagent.host.application;

import com.oviagent.host.OviAgentProperties;
import com.oviagent.host.server.Hub;
import com.oviagent.host.skill.SkillHost;
import com.oviagent.host.skill.SkillRuntime;
import com.oviagent.host.skill.SkillTrialRunner;

import java.util.Map;

/** 供 skill_runtime 在一次性工作区中创建独立 Application（不经过 Spring 容器）。 */
public final class SkillHostFactory {

    private SkillHostFactory() {}

    public static SkillHost create(OviAgentProperties settings) {
        Application host = new Application(settings, new Hub());
        host.start();
        return host;
    }

    public static Map<String, Object> runTrial(SkillHost host, Map<String, Object> payload,
                                              SkillRuntime.Session session) {
        return ((Application) host).runTrialRun(payload, session, session.executor);
    }

    public static void close(SkillHost host) {
        if (host instanceof Application app) {
            app.close();
        }
    }
}
