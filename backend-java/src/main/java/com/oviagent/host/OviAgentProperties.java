package com.oviagent.host;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.nio.file.Path;

/**
 * 与 Python 版 {@code ovi_agent.config.Settings} 对齐的环境配置。
 *
 * <p>所有环境变量统一使用 {@code OVI_AGENT_*} 前缀；默认数据目录为
 * {@code backend-java/.ovi-agent-java}，数据库文件 {@code ovi-agent-java.db}，
 * 以便与 Python 版（{@code backend/.ovi-agent}）在同机并存时互不干扰。</p>
 */
@Component
@ConfigurationProperties(prefix = "ovi-agent")
public class OviAgentProperties {

    private String provider = "openai";
    private String model = "gpt-4.1-mini";
    private String apiKey = "";
    private String baseUrl = "https://api.openai.com/v1";
    private String memoryEmbeddingModel = "";
    private String memoryEmbeddingBaseUrl = "https://api.openai.com/v1";
    private String memoryEmbeddingApiKey = "";
    private String searchProvider = "auto";
    private String tavilyApiKey = "";
    private boolean httpAllowPrivateNetwork = false;
    private String host = "127.0.0.1";
    private int port = 8765;
    private Path dataDir = Path.of(".ovi-agent-java").toAbsolutePath().normalize();
    private Path userSkillsDir = Path.of(System.getProperty("user.home"), ".ovi-agent", "skills");
    private Path workspaceDir = Path.of("workspace").toAbsolutePath().normalize();
    private Path webDir;
    private String allowedOrigins = "http://localhost:8765,http://127.0.0.1:8765";
    private boolean computerEnabled = false;
    private boolean benchmarkContainer = false;
    private int maxSteps = 12;
    private int runWarningTokens = 80000;
    private int runFinalizationTokens = 100000;
    private int runHardTokens = 120000;
    private int runWarningModelCalls = 16;
    private int runFinalizationModelCalls = 20;
    private int runHardModelCalls = 24;

    public Path database() {
        return dataDir.resolve("ovi-agent-java.db");
    }

    public String[] allowedOriginList() {
        return allowedOrigins == null ? new String[0] : allowedOrigins.split(",");
    }

    public void ensureDirs() {
        for (Path p : new Path[]{
                dataDir, workspaceDir, dataDir.resolve("artifacts"), dataDir.resolve("memory"),
                dataDir.resolve("skills"), dataDir.resolve("screenshots"), dataDir.resolve("settings")}) {
            try {
                java.nio.file.Files.createDirectories(p);
            } catch (java.io.IOException e) {
                throw new IllegalStateException("cannot create directory: " + p, e);
            }
        }
    }

    public String getProvider() { return provider; }
    public void setProvider(String provider) { this.provider = provider; }
    public String getModel() { return model; }
    public void setModel(String model) { this.model = model; }
    public String getApiKey() { return apiKey; }
    public void setApiKey(String apiKey) { this.apiKey = apiKey; }
    public String getBaseUrl() { return baseUrl; }
    public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
    public String getMemoryEmbeddingModel() { return memoryEmbeddingModel; }
    public void setMemoryEmbeddingModel(String memoryEmbeddingModel) { this.memoryEmbeddingModel = memoryEmbeddingModel; }
    public String getMemoryEmbeddingBaseUrl() { return memoryEmbeddingBaseUrl; }
    public void setMemoryEmbeddingBaseUrl(String memoryEmbeddingBaseUrl) { this.memoryEmbeddingBaseUrl = memoryEmbeddingBaseUrl; }
    public String getMemoryEmbeddingApiKey() { return memoryEmbeddingApiKey; }
    public void setMemoryEmbeddingApiKey(String memoryEmbeddingApiKey) { this.memoryEmbeddingApiKey = memoryEmbeddingApiKey; }
    public String getSearchProvider() { return searchProvider; }
    public void setSearchProvider(String searchProvider) { this.searchProvider = searchProvider; }
    public String getTavilyApiKey() { return tavilyApiKey; }
    public void setTavilyApiKey(String tavilyApiKey) { this.tavilyApiKey = tavilyApiKey; }
    public boolean isHttpAllowPrivateNetwork() { return httpAllowPrivateNetwork; }
    public void setHttpAllowPrivateNetwork(boolean httpAllowPrivateNetwork) { this.httpAllowPrivateNetwork = httpAllowPrivateNetwork; }
    public String getHost() { return host; }
    public void setHost(String host) { this.host = host; }
    public int getPort() { return port; }
    public void setPort(int port) { this.port = port; }
    public Path getDataDir() { return dataDir; }
    public void setDataDir(Path dataDir) { this.dataDir = dataDir; }
    public Path getUserSkillsDir() { return userSkillsDir; }
    public void setUserSkillsDir(Path userSkillsDir) { this.userSkillsDir = userSkillsDir; }
    public Path getWorkspaceDir() { return workspaceDir; }
    public void setWorkspaceDir(Path workspaceDir) { this.workspaceDir = workspaceDir; }
    public Path getWebDir() { return webDir; }
    public void setWebDir(Path webDir) { this.webDir = webDir; }
    public String getAllowedOrigins() { return allowedOrigins; }
    public void setAllowedOrigins(String allowedOrigins) { this.allowedOrigins = allowedOrigins; }
    public boolean isComputerEnabled() { return computerEnabled; }
    public void setComputerEnabled(boolean computerEnabled) { this.computerEnabled = computerEnabled; }
    public boolean isBenchmarkContainer() { return benchmarkContainer; }
    public void setBenchmarkContainer(boolean benchmarkContainer) { this.benchmarkContainer = benchmarkContainer; }
    public int getMaxSteps() { return maxSteps; }
    public void setMaxSteps(int maxSteps) { this.maxSteps = maxSteps; }
    public int getRunWarningTokens() { return runWarningTokens; }
    public void setRunWarningTokens(int runWarningTokens) { this.runWarningTokens = runWarningTokens; }
    public int getRunFinalizationTokens() { return runFinalizationTokens; }
    public void setRunFinalizationTokens(int runFinalizationTokens) { this.runFinalizationTokens = runFinalizationTokens; }
    public int getRunHardTokens() { return runHardTokens; }
    public void setRunHardTokens(int runHardTokens) { this.runHardTokens = runHardTokens; }
    public int getRunWarningModelCalls() { return runWarningModelCalls; }
    public void setRunWarningModelCalls(int runWarningModelCalls) { this.runWarningModelCalls = runWarningModelCalls; }
    public int getRunFinalizationModelCalls() { return runFinalizationModelCalls; }
    public void setRunFinalizationModelCalls(int runFinalizationModelCalls) { this.runFinalizationModelCalls = runFinalizationModelCalls; }
    public int getRunHardModelCalls() { return runHardModelCalls; }
    public void setRunHardModelCalls(int runHardModelCalls) { this.runHardModelCalls = runHardModelCalls; }
}
