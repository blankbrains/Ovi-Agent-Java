package com.oviagent.host.server;

import com.oviagent.host.util.Json;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiFunction;

/**
 * 维护前端 WebSocket 连接并广播服务端通知（对应 Python {@code server.Hub}），
 * 同时是 {@code /rpc} 的 JSON-RPC 2.0 分发入口。
 */
@Component
public class Hub extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(Hub.class);

    private final Set<WebSocketSession> clients = ConcurrentHashMap.newKeySet();
    private final ExecutorService dispatchPool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "rpc-dispatch");
        t.setDaemon(true);
        return t;
    });

    private volatile BiFunction<String, Map<String, Object>, Object> dispatcher = (m, p) -> null;
    private volatile String webDir;
    private volatile String allowedOrigins;

    public void setDispatcher(BiFunction<String, Map<String, Object>, Object> dispatcher) {
        this.dispatcher = dispatcher;
    }

    public void configureWebGuard(String webDir, String allowedOrigins) {
        this.webDir = webDir;
        this.allowedOrigins = allowedOrigins;
    }

    public boolean webEnabled() {
        return webDir != null && !webDir.isBlank();
    }

    public void broadcast(String method, Map<String, Object> params) {
        ObjectNode payload = Json.obj();
        payload.put("jsonrpc", "2.0");
        payload.put("method", method);
        payload.set("params", Json.MAPPER.valueToTree(params));
        String text = Json.dumps(payload);
        List<WebSocketSession> dead = new ArrayList<>();
        for (WebSocketSession client : List.copyOf(clients)) {
            try {
                send(client, text);
            } catch (Exception e) {
                dead.add(client);
            }
        }
        for (WebSocketSession d : dead) {
            clients.remove(d);
        }
    }

    private void send(WebSocketSession session, String text) throws Exception {
        synchronized (session) {
            if (session.isOpen()) {
                session.sendMessage(new TextMessage(text));
            }
        }
    }

    private void sendJson(WebSocketSession session, ObjectNode node) {
        try {
            send(session, Json.dumps(node));
        } catch (Exception e) {
            log.debug("send failed: {}", e.getMessage());
        }
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        // 与 Python server.py 对齐：配置了 web_dir 时，/rpc 校验 Origin 必须在 allowed_origins 中，否则以 1008 关闭。
        if (webEnabled()) {
            String origin = session.getHandshakeHeaders().getOrigin();
            boolean allowed = false;
            if (origin != null && allowedOrigins != null) {
                for (String item : allowedOrigins.split(",")) {
                    if (origin.equals(item.trim())) { allowed = true; break; }
                }
            }
            if (!allowed) {
                try {
                    session.close(org.springframework.web.socket.CloseStatus.POLICY_VIOLATION.withReason("origin not allowed"));
                } catch (Exception ignored) {
                }
                return;
            }
        }
        clients.add(session);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, org.springframework.web.socket.CloseStatus status) {
        clients.remove(session);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        String text = message.getPayload();
        com.fasterxml.jackson.databind.JsonNode payload;
        try {
            payload = Json.MAPPER.readTree(text);
        } catch (Exception e) {
            ObjectNode err = Json.obj();
            err.put("jsonrpc", "2.0");
            err.putNull("id");
            err.set("error", Json.obj("code", -32700, "message", "Parse error"));
            sendJson(session, err);
            return;
        }
        // 每个请求独立线程处理，长任务（conversation.send）不阻塞同连接上的其它请求。
        dispatchPool.submit(() -> handle(session, payload));
    }

    private void handle(WebSocketSession ws, com.fasterxml.jackson.databind.JsonNode payload) {
        com.fasterxml.jackson.databind.JsonNode idNode = payload != null && payload.isObject() ? payload.get("id") : null;
        Object requestId = (idNode == null || idNode.isNull()) ? null : Json.toJava(idNode);

        boolean valid = payload != null && payload.isObject()
                && payload.has("jsonrpc") && "2.0".equals(payload.get("jsonrpc").asText())
                && payload.has("method") && payload.get("method").isTextual()
                && (!payload.has("params") || payload.get("params").isObject() || payload.get("params").isNull());
        if (!valid) {
            ObjectNode err = Json.obj();
            err.put("jsonrpc", "2.0");
            err.set("id", Json.MAPPER.valueToTree(requestId));
            err.set("error", Json.obj("code", -32600, "message", "Invalid Request"));
            sendJson(ws, err);
            return;
        }
        String method = payload.get("method").asText();
        Map<String, Object> params = payload.has("params") && payload.get("params").isObject()
                ? Json.toMap(payload.get("params")) : new java.util.LinkedHashMap<>();

        Object result;
        try {
            result = dispatcher.apply(method, params);
        } catch (RpcFault exc) {
            if (requestId != null) {
                ObjectNode err = Json.obj();
                err.put("jsonrpc", "2.0");
                err.set("id", Json.MAPPER.valueToTree(requestId));
                ObjectNode e = Json.obj();
                e.put("code", exc.code());
                e.put("message", exc.rpcMessage());
                if (exc.data() != null) {
                    e.set("data", Json.MAPPER.valueToTree(exc.data()));
                }
                err.set("error", e);
                sendJson(ws, err);
            }
            return;
        } catch (MethodNotFound notFound) {
            if (requestId != null) {
                ObjectNode err = Json.obj();
                err.put("jsonrpc", "2.0");
                err.set("id", Json.MAPPER.valueToTree(requestId));
                err.set("error", Json.obj("code", -32601, "message", "Method not found: " + method));
                sendJson(ws, err);
            }
            return;
        } catch (Exception exc) {
            log.error("RPC method {} failed", method, exc);
            if (requestId != null) {
                ObjectNode err = Json.obj();
                err.put("jsonrpc", "2.0");
                err.set("id", Json.MAPPER.valueToTree(requestId));
                err.set("error", Json.obj("code", -32603, "message", "Internal error"));
                sendJson(ws, err);
            }
            return;
        }
        if (requestId != null) {
            ObjectNode resp = Json.obj();
            resp.put("jsonrpc", "2.0");
            resp.set("id", Json.MAPPER.valueToTree(requestId));
            resp.set("result", Json.MAPPER.valueToTree(result));
            sendJson(ws, resp);
        }
    }

    /** 方法不存在时抛出，由 Hub 转成 -32601。 */
    public static class MethodNotFound extends RuntimeException {
        public MethodNotFound(String method) {
            super(method);
        }
    }
}
