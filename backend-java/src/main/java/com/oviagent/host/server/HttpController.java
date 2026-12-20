package com.oviagent.host.server;

import com.oviagent.host.OviAgentProperties;
import com.oviagent.host.application.Application;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** 与 Python 版 server.py 一致的 HTTP 端点：{@code /health}、交付物与截图下载。 */
@RestController
public class HttpController {

    private static final Set<String> LOOPBACK = Set.of("127.0.0.1", "::1", "localhost", "testclient", "0:0:0:0:0:0:0:1");
    private static final java.util.regex.Pattern HEX_ID = java.util.regex.Pattern.compile("^[0-9a-f]{32}$");

    private final OviAgentProperties properties;
    private final Application application;

    public HttpController(OviAgentProperties properties, Application application) {
        this.properties = properties;
        this.application = application;
    }

    @GetMapping("/health")
    public Map<String, Object> health() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("status", "ok");
        out.put("provider", properties.getProvider());
        out.put("model", properties.getModel());
        out.put("version", Application.VERSION);
        return out;
    }

    @GetMapping("/artifacts/{artifactId}/content")
    public ResponseEntity<byte[]> artifactContent(@PathVariable String artifactId, HttpServletRequest request) {
        if (!requireLocal(request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("{\"detail\":\"forbidden\"}".getBytes());
        }
        if (!HEX_ID.matcher(artifactId).matches()) {
            return notFound();
        }
        Path path = application.artifactPath(artifactId);
        if (path == null) {
            return notFound();
        }
        try {
            Object result = application.call("artifact.get", new LinkedHashMap<>(Map.of("id", artifactId)));
            if (result instanceof Map<?, ?> m && m.get("artifact") instanceof Map<?, ?> artifact) {
                return fileResponse(path, artifact);
            }
        } catch (Exception e) {
            return notFound();
        }
        return notFound();
    }

    @GetMapping("/computer/screenshots/{observationId}.png")
    public ResponseEntity<byte[]> computerScreenshot(@PathVariable String observationId, HttpServletRequest request) {
        if (!requireLocal(request)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("{\"detail\":\"forbidden\"}".getBytes());
        }
        if (!HEX_ID.matcher(observationId).matches()) {
            return notFound();
        }
        Path root = properties.getDataDir().resolve("screenshots").toAbsolutePath().normalize();
        Path path = root.resolve(observationId + ".png").normalize();
        if (!path.startsWith(root) || !Files.isRegularFile(path)) {
            return notFound();
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(path);
        } catch (IOException e) {
            return notFound();
        }
        return ResponseEntity.ok()
                .contentType(MediaType.IMAGE_PNG)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(bytes);
    }

    private ResponseEntity<byte[]> fileResponse(Path path, Map<?, ?> artifact) {
        try {
            byte[] bytes = Files.readAllBytes(path);
            String mime = artifact.get("mime_type") == null ? null : String.valueOf(artifact.get("mime_type"));
            String filename = artifact.get("filename") == null ? "artifact" : String.valueOf(artifact.get("filename"));
            MediaType mediaType = mime == null || mime.isBlank()
                    ? MediaType.APPLICATION_OCTET_STREAM
                    : MediaType.parseMediaType(mime);
            return ResponseEntity.ok()
                    .contentType(mediaType)
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + filename.replace("\"", "") + "\"")
                    .body(bytes);
        } catch (IOException e) {
            return notFound();
        }
    }

    private boolean requireLocal(HttpServletRequest request) {
        if (properties.getWebDir() != null && !properties.getWebDir().toString().isBlank()
                && java.nio.file.Files.isDirectory(properties.getWebDir())) {
            return true; // Docker 端口仅绑定宿主机 loopback；容器内看到的是网关地址。
        }
        String host = request.getRemoteAddr();
        return host != null && LOOPBACK.contains(host);
    }

    private ResponseEntity<byte[]> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"detail\":\"not found\"}".getBytes());
    }
}
