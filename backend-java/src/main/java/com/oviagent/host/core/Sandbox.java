package com.oviagent.host.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** 与 Python {@code ovi_agent.sandbox} 对齐：路径解析、环境变量白名单、macOS Seatbelt、拒绝降级。 */
public class Sandbox {

    public static class SandboxError extends RuntimeException {
        public SandboxError(String message) {
            super(message);
        }
    }

    public static class ProcessResult {
        public final int returncode;
        public final String stdout;
        public final String stderr;

        public ProcessResult(int returncode, String stdout, String stderr) {
            this.returncode = returncode;
            this.stdout = stdout;
            this.stderr = stderr;
        }
    }

    public static class ProcessLaunch {
        public final List<String> command;
        public final Path cwd;
        public final Map<String, String> env;
        public final Path profilePath;
        public final String backend;

        public ProcessLaunch(List<String> command, Path cwd, Map<String, String> env, Path profilePath, String backend) {
            this.command = command;
            this.cwd = cwd;
            this.env = env;
            this.profilePath = profilePath;
            this.backend = backend;
        }
    }

    private static final Set<String> SAFE_ENV = Set.of(
            "PATH", "PATHEXT", "SYSTEMROOT", "WINDIR", "COMSPEC", "TEMP", "TMP",
            "LANG", "LC_ALL", "TERM", "USERPROFILE", "HOME"
    );

    private final Path workspace;

    public Sandbox(Path workspace) {
        this.workspace = workspace.toAbsolutePath().normalize();
    }

    public Path workspace() {
        return workspace;
    }

    public Path resolve(String raw) {
        return resolve(raw, false);
    }

    public Path resolve(String raw, boolean mustExist) {
        // resolve 会折叠 .. 和符号链接，再确认结果仍位于工作区内。
        Path candidate;
        try {
            candidate = workspace.resolve(raw == null ? "" : raw).toAbsolutePath().normalize();
            if (Files.exists(candidate)) {
                candidate = candidate.toRealPath();
            }
        } catch (IOException e) {
            candidate = workspace.resolve(raw == null ? "" : raw).toAbsolutePath().normalize();
        }
        if (!candidate.startsWith(workspace)) {
            throw new SandboxError("Path escapes the workspace");
        }
        if (mustExist && !Files.exists(candidate)) {
            throw new SandboxError("Path does not exist: " + raw);
        }
        return candidate;
    }

    public Map<String, String> cleanEnvironment(Map<String, Object> additions) {
        // 子进程只继承启动必需变量和显式配置，避免把宿主机凭据带进去。
        Map<String, String> env = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : System.getenv().entrySet()) {
            if (SAFE_ENV.contains(e.getKey().toUpperCase(Locale.ROOT))) {
                env.put(e.getKey(), e.getValue());
            }
        }
        if (additions != null) {
            for (Map.Entry<String, Object> e : additions.entrySet()) {
                String name = String.valueOf(e.getKey());
                if (name.isEmpty() || name.contains("=") || name.indexOf('\0') >= 0) {
                    throw new SandboxError("Invalid environment variable name: '" + name + "'");
                }
                env.put(name, e.getValue() == null ? "" : String.valueOf(e.getValue()));
            }
        }
        return env;
    }

    /** Shell 与 MCP 共用此入口；创建子进程前先确认隔离策略可执行。 */
    public ProcessLaunch prepareLaunch(String executable, List<String> args, Path cwd, Map<String, Object> env,
                                       String filesystem, String network,
                                       List<String> readableRoots, List<String> writableRoots, List<String> allowedDomains) {
        if (!Set.of("host", "workspace", "readonly").contains(filesystem) || !Set.of("allowed", "denied").contains(network)) {
            throw new SandboxError("Unsupported sandbox policy; process was not started");
        }
        if ((readableRoots != null && !readableRoots.isEmpty())
                || (writableRoots != null && !writableRoots.isEmpty())
                || (allowedDomains != null && !allowedDomains.isEmpty())) {
            throw new SandboxError("Custom sandbox roots and domain allowlists are unavailable; process was not started");
        }
        Path working = (cwd == null ? workspace : cwd.toAbsolutePath().normalize());
        if (!working.startsWith(workspace)) {
            throw new SandboxError("Process cwd escapes the workspace");
        }
        List<String> command = new ArrayList<>();
        command.add(executable);
        if (args != null) command.addAll(args);
        Path profilePath = null;
        String backend = "host";
        if (!"host".equals(filesystem) || !"allowed".equals(network)) {
            // 宿主机不支持隔离时直接拒绝，不能悄悄退化为裸执行。
            if (!isDarwin()) {
                throw new SandboxError("Workspace sandbox is unavailable on this platform; process was not started");
            }
            String sandboxExec = findOnPath("sandbox-exec");
            if (sandboxExec == null) sandboxExec = "/usr/bin/sandbox-exec";
            if (!Files.isRegularFile(Path.of(sandboxExec))) {
                throw new SandboxError("macOS sandbox-exec is unavailable; process was not started");
            }
            profilePath = seatbeltProfile(filesystem, network);
            List<String> wrapped = new ArrayList<>();
            wrapped.add(sandboxExec);
            wrapped.add("-f");
            wrapped.add(profilePath.toString());
            wrapped.addAll(command);
            command = wrapped;
            backend = "macos-seatbelt";
        }
        return new ProcessLaunch(command, working, cleanEnvironment(env), profilePath, backend);
    }

    public ProcessResult run(String executable, List<String> args, Path cwd, Map<String, Object> env,
                             double timeoutSeconds, String filesystem, String network) {
        ProcessLaunch launch = prepareLaunch(executable, args, cwd, env, filesystem, network, null, null, null);
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(launch.command);
            pb.directory(launch.cwd.toFile());
            pb.environment().clear();
            pb.environment().putAll(launch.env);
            pb.redirectInput(ProcessBuilder.Redirect.from(nullDevice()));
            process = pb.start();
            Process running = process;
            StreamCollector out = new StreamCollector(running.getInputStream());
            StreamCollector err = new StreamCollector(running.getErrorStream());
            out.start();
            err.start();
            boolean finished = running.waitFor((long) (timeoutSeconds * 1000), TimeUnit.MILLISECONDS);
            if (!finished) {
                running.destroyForcibly();
                running.waitFor(5, TimeUnit.SECONDS);
                throw new SandboxError("Process timed out after " + trimNumber(timeoutSeconds) + "s");
            }
            out.join(5000);
            err.join(5000);
            return new ProcessResult(running.exitValue(), out.text(), err.text());
        } catch (IOException e) {
            throw new SandboxError("Failed to start process: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (process != null) process.destroyForcibly();
            throw new SandboxError("Process interrupted");
        } finally {
            if (launch.profilePath != null) {
                try {
                    Files.deleteIfExists(launch.profilePath);
                } catch (IOException ignored) {
                }
            }
        }
    }

    private static java.io.File nullDevice() {
        return new java.io.File(isWindows() ? "NUL" : "/dev/null");
    }

    private static String trimNumber(double value) {
        if (value == Math.rint(value)) return String.valueOf((long) value);
        return String.valueOf(value);
    }

    private static final class StreamCollector extends Thread {
        private final InputStream in;
        private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

        StreamCollector(InputStream in) {
            this.in = in;
            setDaemon(true);
        }

        @Override
        public void run() {
            try {
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) != -1) {
                    buffer.write(chunk, 0, n);
                }
            } catch (IOException ignored) {
            }
        }

        String text() {
            return buffer.toString(StandardCharsets.UTF_8);
        }
    }

    private Path seatbeltProfile(String filesystem, String network) {
        String workspacePath = workspace.toString().replace("\"", "\\\"");
        List<String> rules = new ArrayList<>();
        rules.add("(version 1)");
        rules.add("(deny default)");
        rules.add("(allow process*)");
        rules.add("(allow sysctl-read)");
        rules.add("(allow mach-lookup)");
        rules.add("(allow file-read* (subpath \"/System\") (subpath \"/usr\") (subpath \"/Library\"))");
        rules.add("(allow file-read* (subpath \"" + workspacePath + "\"))");
        if ("workspace".equals(filesystem)) {
            rules.add("(allow file-write* (subpath \"" + workspacePath + "\"))");
        } else if ("host".equals(filesystem)) {
            rules.add("(allow file-read* file-write*)");
        }
        if ("allowed".equals(network)) {
            rules.add("(allow network*)");
        }
        try {
            Path profile = Files.createTempFile("ovi-agent-sandbox-", ".sb");
            Files.writeString(profile, String.join("\n", rules), StandardCharsets.UTF_8);
            return profile;
        } catch (IOException e) {
            throw new SandboxError("Cannot create sandbox profile: " + e.getMessage());
        }
    }

    public static boolean isWindows() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    }

    public static boolean isDarwin() {
        return System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("mac");
    }

    public static String platform() {
        if (isDarwin()) return "darwin";
        if (isWindows()) return "win32";
        return "linux";
    }

    private static String findOnPath(String name) {
        String path = System.getenv("PATH");
        if (path == null) return null;
        for (String dir : path.split(java.io.File.pathSeparator)) {
            Path candidate = Path.of(dir, name);
            if (Files.isExecutable(candidate)) return candidate.toString();
        }
        return null;
    }
}
