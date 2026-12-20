package com.oviagent.host;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 对照 Python test_server.test_web_bundle_and_origin_guard：内置前端静态资源与来源校验。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class WebBundleTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Path root = createRoot();

    private static Path createRoot() {
        try {
            Path dir = Files.createTempDirectory("ovi-agent-web-test");
            Path web = dir.resolve("web");
            Files.createDirectories(web);
            Files.writeString(web.resolve("index.html"), "<h1>Ovi-Agent</h1>");
            return dir;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("ovi-agent.data-dir", () -> root.resolve("data").toString());
        registry.add("ovi-agent.workspace-dir", () -> root.resolve("workspace").toString());
        registry.add("ovi-agent.web-dir", () -> root.resolve("web").toString());
        registry.add("ovi-agent.allowed-origins", () -> "http://localhost:8765");
    }

    @LocalServerPort
    int port;

    @Autowired
    TestRestTemplate rest;

    @Test
    void webBundleIsServedAtRoot() {
        ResponseEntity<String> response = rest.getForEntity("/index.html", String.class);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertTrue(String.valueOf(response.getBody()).contains("Ovi-Agent"));
        ResponseEntity<String> root = rest.getForEntity("/", String.class);
        assertTrue(root.getStatusCode().is2xxSuccessful() || root.getStatusCode().is3xxRedirection());
    }

    @Test
    void rpcWorksWithAllowedOriginAndRejectsUntrustedOrigin() throws Exception {
        BlockingQueue<String> queue = new LinkedBlockingQueue<>();
        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        headers.setOrigin("http://localhost:8765");
        headers.setHost(java.net.InetSocketAddress.createUnresolved("localhost", 8765));
        StandardWebSocketClient client = new StandardWebSocketClient();
        WebSocketSession session = client.execute(new TextWebSocketHandler() {
            @Override
            protected void handleTextMessage(WebSocketSession s, TextMessage message) {
                queue.add(message.getPayload());
            }
        }, headers, URI.create("ws://localhost:" + port + "/rpc")).get(5, TimeUnit.SECONDS);
        session.sendMessage(new TextMessage("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"system.info\",\"params\":{}}"));
        JsonNode reply = MAPPER.readTree(queue.poll(5, TimeUnit.SECONDS));
        assertEquals("Ovi-Agent", reply.get("result").get("name").asText());
        session.close();

        WebSocketHttpHeaders badHeaders = new WebSocketHttpHeaders();
        badHeaders.setOrigin("https://untrusted.example");
        WebSocketSession bad = client.execute(new TextWebSocketHandler() {
        }, badHeaders, URI.create("ws://localhost:" + port + "/rpc")).get(5, TimeUnit.SECONDS);
        // 服务端在 afterConnectionEstablished 中关闭连接（对应 Python 的 ws.close(code=1008)）。
        long deadline = System.currentTimeMillis() + 5000;
        while (bad.isOpen() && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertFalse(bad.isOpen(), "untrusted origin connection should be closed by server");
    }
}
