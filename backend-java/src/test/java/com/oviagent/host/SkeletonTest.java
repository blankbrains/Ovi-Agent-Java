package com.oviagent.host;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.nio.file.Path;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class SkeletonTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path tempRoot = createTempRoot();

    private static Path createTempRoot() {
        try {
            return java.nio.file.Files.createTempDirectory("ovi-agent-java-test");
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("ovi-agent.data-dir", () -> tempRoot.resolve("data").toString());
        registry.add("ovi-agent.workspace-dir", () -> tempRoot.resolve("workspace").toString());
    }

    @LocalServerPort
    int port;

    @Autowired
    TestRestTemplate rest;

    @Test
    void healthAndSystemInfo() throws Exception {
        JsonNode health = MAPPER.readTree(rest.getForObject("/health", String.class));
        assertEquals("ok", health.get("status").asText());
        assertEquals("Ovi-Agent", rpc("system.info").get("result").get("name").asText());
    }

    @Test
    void rpcErrorsAreStructured() throws Exception {
        assertEquals(-32601, rpc("missing").get("error").get("code").asInt());

        BlockingQueue<String> queue = new LinkedBlockingQueue<>();
        WebSocketSession session = connect(queue);
        session.sendMessage(new TextMessage("not json"));
        JsonNode parsed = MAPPER.readTree(queue.poll(5, TimeUnit.SECONDS));
        assertEquals(-32700, parsed.get("error").get("code").asInt());
        session.close();
    }

    private JsonNode rpc(String method) throws Exception {
        BlockingQueue<String> queue = new LinkedBlockingQueue<>();
        WebSocketSession session = connect(queue);
        session.sendMessage(new TextMessage("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"" + method + "\",\"params\":{}}"));
        String reply = queue.poll(5, TimeUnit.SECONDS);
        session.close();
        assertNotNull(reply, "no reply for " + method);
        return MAPPER.readTree(reply);
    }

    private WebSocketSession connect(BlockingQueue<String> queue) throws Exception {
        StandardWebSocketClient client = new StandardWebSocketClient();
        return client.execute(new TextWebSocketHandler() {
            @Override
            protected void handleTextMessage(WebSocketSession session, TextMessage message) {
                queue.add(message.getPayload());
            }
        }, "ws://127.0.0.1:" + port + "/rpc").get(5, TimeUnit.SECONDS);
    }
}
