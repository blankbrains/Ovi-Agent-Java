# Ovi-Agent Host (Java) — 主应用镜像
# 阶段 1：构建桌面端（与 Python 版共用同一套 Electron/React 前端，后端协议 1:1 兼容）
FROM node:20-bookworm-slim AS frontend
WORKDIR /build/desktop
COPY desktop/package.json desktop/package-lock.json ./
RUN npm ci --ignore-scripts --no-audit --no-fund
COPY desktop/ ./
RUN npm run build

# 阶段 2：构建 Java Host（Spring Boot 可执行 jar）
FROM maven:3.9-eclipse-temurin-17 AS backend
WORKDIR /build
COPY backend-java/pom.xml ./
RUN mvn -B -q dependency:go-offline
COPY backend-java/src ./src
RUN mvn -B -q -DskipTests package

# 阶段 3：运行时精简镜像（含 node，供 MCP stdio 子进程使用；与 Python 版镜像能力对齐）
FROM eclipse-temurin:17-jre-jammy
ENV OVI_AGENT_HOST=0.0.0.0 \
    OVI_AGENT_PORT=8765 \
    OVI_AGENT_DATA_DIR=/var/lib/ovi-agent/data \
    OVI_AGENT_WORKSPACE_DIR=/var/lib/ovi-agent/workspace \
    OVI_AGENT_USER_SKILLS_DIR=/var/lib/ovi-agent/skills \
    OVI_AGENT_WEB_DIR=/app/web \
    JAVA_OPTS="-Xms128m -Xmx512m"
WORKDIR /app
RUN apt-get update && apt-get install -y --no-install-recommends git curl ca-certificates gnupg \
    && curl -fsSL https://deb.nodesource.com/setup_20.x | bash - \
    && apt-get install -y --no-install-recommends nodejs \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 10001 --create-home ovi-agent \
    && mkdir -p /var/lib/ovi-agent/data /var/lib/ovi-agent/workspace /var/lib/ovi-agent/skills \
    && chown -R ovi-agent:ovi-agent /var/lib/ovi-agent
COPY --from=backend /build/target/ovi-agent-host.jar /app/ovi-agent-host.jar
COPY --from=frontend /build/desktop/dist /app/web
USER ovi-agent
EXPOSE 8765
HEALTHCHECK --interval=30s --timeout=3s --start-period=20s --retries=3 \
  CMD curl -fsS http://127.0.0.1:8765/health || exit 1
CMD ["sh", "-c", "exec java $JAVA_OPTS -jar /app/ovi-agent-host.jar"]
