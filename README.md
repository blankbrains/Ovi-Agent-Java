# Ovi-Agent

一套从零实现的长任务本地 AI Agent Harness：**Electron 桌面工作台 + Java Host（Spring Boot 3 + Java 17）**，通过 WebSocket JSON-RPC 2.0 提供 70 个方法，覆盖 Run 生命周期与检查点恢复、三级预算、上下文四道压缩闸门、审批门与沙箱、分层记忆、MCP 扩展、Skill 学习与人类门控 RSI、自动化调度与基准评测。

- 仓库：https://github.com/blankbrains/Ovi-Agent-Java
- 文档站：https://blankbrains.github.io/Ovi-Agent-Java/ （项目指南：`/java/`）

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
- OpenAI（Chat Completions / Responses）、Qwen、DeepSeek 和 Anthropic Messages 模型配置；主模型与四类后台角色（反思/维护/摘要/技能学习）可分别指定
- macOS 应用观察、截图、可访问性元素树、元素引用点击、输入、按键、滚动、应用/窗口聚焦
- Computer Run 独占租约、Session 校验与过期 Observation 拒绝机制
- 人类门控 RSI：单点编辑 A/B → 回归/留出集 → 统计决策（bootstrap CI / 符号检验 / Bonferroni）→ 消融与 Shapley 归因 → 人工 5 项检查 + `winner_hash` 校验

## 快速开始

### 构建与测试（Docker 或服务器）

```bash
cd backend-java
mvn -B test          # 66 个 JUnit 5 用例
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

### 模型配置

环境变量（启动默认值）：

```bash
export OVI_AGENT_PROVIDER=openai                  # openai / qwen / deepseek / anthropic
export OVI_AGENT_MODEL=qwen4-35b-a3b
export OVI_AGENT_BASE_URL=http://<host>:<port>/v1
export OVI_AGENT_API_KEY=sk-...
```

也可以在桌面端「设置」页填写（`model_settings.update`）：`api_key` 只进系统密钥链或环境变量，不入库（Linux 容器无系统密钥链，请用 `OVI_AGENT_<PROVIDER>_API_KEY` 环境变量，如 `OVI_AGENT_QWEN_API_KEY`）；`model_settings.test` 做连通性测试。`base_url` 兼容任意 OpenAI Chat Completions 兼容网关。

### Docker 部署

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
    ├── application/Application.java  70 个 RPC handler、executeRun 主循环、审批、自动化、postRun
    ├── server/                     WebSocket JSON-RPC Hub、/health、/artifacts、/computer/screenshots
    ├── database/                   SQLite schema v6（21 张表）、WAL、升级前 VACUUM INTO 备份
    ├── core/                       预算、上下文四道闸门、沙箱、权限 HMAC、密钥、检查点、证据、记忆/Wiki/Task
    ├── agent/                      模型客户端（三协议 SSE）、工具定义与执行器、MCP、电脑操作
    ├── skill/                      RSI 协议、试跑引擎（fixture/runtime/docker）、分析统计、记录回放
    └── benchmark/                  SWE-bench / FeatureBench 批量推理与容器 worker
desktop/                            Electron + React 桌面端
native/                             macOS Swift 辅助进程（经 stdio JSON 协议调用）
docs/                               项目指南 + 24 张架构图 + 静态文档站
scripts/                            build_docs_site.py 文档站生成器
Dockerfile / compose.yaml           主应用镜像（三阶段：前端构建 → Maven 打包 → JRE 运行时）
```

## 对外契约

- **WebSocket**：`ws://127.0.0.1:8765/rpc`，JSON-RPC 2.0；**70 个 RPC 方法**
- **HTTP**：`GET /health`、`GET /artifacts/{id}/content`、`GET /computer/screenshots/{id}.png`
- **SQLite**：schema v6、21 张表、FTS5 trigram、`user_version=6`
- **环境变量**：`OVI_AGENT_*` 全量支持（见 `application.yml`）
- **行为不变量**：三级预算（80k/100k/120k、16/20/24 次）、压缩四道闸门、审批 HMAC 参数绑定、沙箱拒绝降级、检查点恢复、自动化 `BEGIN IMMEDIATE` 幂等、候选 5 项人工审核、RSI 发布门槛

## 验证

```bash
cd backend-java && mvn -B test      # JUnit 5：66 passed
cd desktop && npm test && npm run typecheck && npm run build
```

## 基准评测

入口 `com.oviagent.host.benchmark.Benchmark`（从 HuggingFace datasets-server 拉取任务行）：

```bash
java -cp backend-java/target/ovi-agent-host.jar com.oviagent.host.benchmark.Benchmark \
  swebench --limit 1 --image ovi-agent:benchmark-java --output runs/swe-smoke.jsonl
```

评测仅开放本地仓库工具（`read_file`、`list_files`、`write_file`、`shell`），禁用 web_search / HTTP / MCP / 电脑工具。
