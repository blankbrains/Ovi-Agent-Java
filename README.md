# Ovi-Agent（Java 版）

一套从零实现的长任务本地 AI Agent Harness 的 **Java 后端移植版**。它提供 Electron 桌面工作区、Java Host（Spring Boot 3 + Java 17）、JSON-RPC 2.0 通信、长期运行管理、审批、自动化、交付物、记忆、扩展能力。

> 本仓库是 `Ovi-Agent` 的独立 Java 版本，与 Python 版（https://github.com/blankbrains/Ovi-Agent ）**并存**：
> 代码、文档、Docker 镜像、GitHub 仓库与 Pages 站点均为独立的两套，但对外契约（70 个 RPC 方法、HTTP 端点、SQLite schema v6、`OVI_AGENT_*` 环境变量、行为不变量）保持 1:1 兼容，现有桌面端 `desktop/` 不改一行代码即可直连。

## 与 Python 版的关系

| 维度 | Python 版 | Java 版（本仓库） |
|---|---|---|
| 仓库 | `blankbrains/Ovi-Agent` | `blankbrains/Ovi-Agent-Java` |
| 后端目录 | `backend/ovi_agent/`（FastAPI + uvicorn + aiosqlite） | `backend-java/`（Spring Boot 3 + sqlite-jdbc + Jackson） |
| 默认数据目录 | `backend/.ovi-agent` | `backend-java/.ovi-agent-java` |
| 默认数据库 | `ovi-agent.db` | `ovi-agent-java.db` |
| 文档站点 | `https://blankbrains.github.io/Ovi-Agent/python/` | `https://blankbrains.github.io/Ovi-Agent-Java/java/` |
| 桌面端 / Swift helper | 原样复用（不改代码） | 原样复用（不改代码） |
| 构建/测试/运行 | 服务器或 Docker | 服务器或 Docker（本机仅保留代码与文档） |

两套默认端口都是 `127.0.0.1:8765`（桌面端硬编码直连），同机并存时可用 `OVI_AGENT_PORT` / `OVI_AGENT_DATA_DIR` 覆盖。

## 功能

- 对话与多步工具执行，支持流式回答、推理片段、工具状态、普通模式和无副作用计划模式
- 每个模型步骤的上下文预算检查、长工具结果压缩、滚动摘要，以及核心记忆/任务/Skill 上下文注入
- Run 生命周期、检查点、中断、恢复、用量统计、证据存档与完整 Trace；可按需查看持久化的模型输入和工具声明
- 敏感工具操作审批，电脑操作提供独立置顶审批窗口
- 一次性、间隔与 Cron 自动化（cron-utils，支持 IANA 时区）
- 文件与 URL 交付物发布、预览和下载
- 长期记忆、核心记忆、运行后反思、容量维护、跨会话消息搜索，以及带步骤的持续任务
- Skill 安装、启停、删除、扩展预览导入和“重复成功任务 → 待审核 Skill 候选”学习闭环
- MCP Server 配置、启停、环境变量白名单、工作区约束和 macOS Seatbelt 策略；不支持隔离的平台默认拒绝启动需沙箱的进程
- OpenAI（Chat Completions / Responses）、DeepSeek、Qwen 和 Anthropic Messages 模型配置
- macOS 应用观察、截图、可访问性元素树、元素引用点击、输入、按键、滚动、应用/窗口聚焦
- Computer Run 独占租约、Session 校验与过期 Observation 拒绝机制
- 人类门控 RSI：单点编辑 A/B → 回归/留出集 → 统计决策（bootstrap CI / 符号检验 / Bonferroni）→ 消融与 Shapley 归因 → 人工 5 项检查 + `winner_hash` 校验

## 快速开始

### 构建与测试（Docker 或服务器）

```bash
cd backend-java
mvn -B test          # 62 个 JUnit 5 用例
mvn -B package       # 产出 target/ovi-agent-host.jar（可执行 fat jar）
```

### 启动 Host

```bash
java -jar backend-java/target/ovi-agent-host.jar                  # 默认 127.0.0.1:8765
java -jar backend-java/target/ovi-agent-host.jar --port 8766      # 或 OVI_AGENT_PORT=8766
java -jar backend-java/target/ovi-agent-host.jar chat             # CLI 对话
java -jar backend-java/target/ovi-agent-host.jar serve            # 等价于默认 serve
```

首次启动在 `backend-java/.ovi-agent-java/` 创建数据库、设置、记忆、技能和交付物目录（可用 `OVI_AGENT_DATA_DIR` 覆盖）。

### Docker 本机部署

```bash
docker compose up --build -d      # 镜像 ovi-agent:java，端口仅映射 127.0.0.1:8765
docker compose ps
docker compose logs -f ovi_agent
```

RSI 评测镜像：

```bash
cd backend-java
docker build -f Dockerfile.rsi -t ovi-agent:rsi-java .
```

### 与桌面端联调

```bash
cd desktop
npm install
npm run electron:dev      # 桌面端默认连接 ws://127.0.0.1:8765/rpc
```

## 目录结构

```
backend-java/                       Java Host（Maven 工程）
├── pom.xml                         Spring Boot 3.5 + Java 17 + sqlite-jdbc + cron-utils + Jackson
├── Dockerfile.rsi                  RSI 一次性评测镜像
└── src/main/java/com/oviagent/host/
    ├── OviAgentApplication.java    Spring Boot 入口（兼容 --host/--port/chat/serve/skill-worker）
    ├── Cli.java                    CLI：chat / serve / skill-worker
    ├── OviAgentProperties.java     OVI_AGENT_* 环境变量绑定
    ├── application/Application.java  70 个 RPC handler、_execute_run 主循环、审批、自动化、post_run
    ├── server/                     WebSocket JSON-RPC Hub、/health、/artifacts、/computer/screenshots
    ├── database/                   SQLite schema v6（21 张表）、WAL、升级前 VACUUM INTO 备份
    ├── core/                       预算、上下文四道闸门、沙箱、权限 HMAC、密钥、检查点、证据、记忆/Wiki/Task
    ├── agent/                      模型客户端（三协议 SSE）、工具定义与执行器、MCP、电脑操作
    ├── skill/                      RSI 协议、试跑引擎（fixture/runtime/docker）、分析统计、记录回放
    └── benchmark/                  SWE-bench / FeatureBench 批量推理与容器 worker
desktop/                            Electron + React 桌面端（原样复用，不改代码）
native/                             macOS Swift 辅助进程（Java 侧按 stdio JSON 协议调用）
docs/                               Java 版项目指南 + 24 张架构图 + 静态文档站（双版本）
scripts/                            build_docs_site.py 等工具链
Dockerfile / compose.yaml           主应用镜像（三阶段：前端构建 → Maven 打包 → JRE 运行时）
```

## 对外契约（硬约束）

- **WebSocket**：`ws://127.0.0.1:8765/rpc`，JSON-RPC 2.0；**70 个 RPC 方法**与 Python 版同名同参同返回
- **HTTP**：`GET /health`、`GET /artifacts/{id}/content`、`GET /computer/screenshots/{id}.png`
- **SQLite**：schema v6、21 张表、FTS5 trigram、`user_version=6`，与 Python 版同一 schema（可互换读取）
- **环境变量**：`OVI_AGENT_*` 全量支持（见 `application.yml`）
- **行为不变量**：三级预算（80k/100k/120k、16/20/24 次）、压缩四道闸门、审批 HMAC 参数绑定、沙箱拒绝降级、检查点恢复、自动化 `BEGIN IMMEDIATE` 幂等、候选 5 项人工审核、RSI 发布门槛

## 验证

```bash
cd backend-java && mvn -B test      # JUnit 5：62 passed
cd desktop && npm test && npm run typecheck && npm run build
```

## 基准评测

入口 `com.oviagent.host.benchmark.Benchmark`（从 HuggingFace datasets-server 拉取任务行，无需 Python `datasets` 依赖）：

```bash
java -cp backend-java/target/ovi-agent-host.jar com.oviagent.host.benchmark.Benchmark \
  swebench --limit 1 --image ovi-agent:benchmark-java --output runs/swe-smoke.jsonl
```

评测仅开放本地仓库工具（`read_file`、`list_files`、`write_file`、`shell`），禁用 web_search / HTTP / MCP / 电脑工具。
