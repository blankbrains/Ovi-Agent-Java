# Ovi-Agent 长任务自进化桌面 AI Agent Harness

> 本文档面向项目介绍、技术复盘与面试讲解，是 **Ovi-Agent（Java 版）** 的项目指南。
>
> 这是一套完整独立的实现：Electron 桌面工作台 + Spring Boot 3 Host（Java 17）+ 原生 WebSocket JSON-RPC 2.0、70 个 RPC 方法、4 个 HTTP/WS 端点、SQLite schema v6（21 张表 + FTS5）、`OVI_AGENT_*` 环境变量与全套行为不变量。
>
> 全文配 24 张彩色分层架构图（`docs/diagrams/*.svg`），每个模块都有「整体图 + 实现细节图」；图后附文字说明与关键代码位置。

## 目录

### 按模块顺序跳转

| 模块 | 章节 | 直达 |
|---|---|---|
| **① 项目与背景** | 一、二、三 | [一、项目简介与定位](#一项目简介与定位) · [二、前置知识](#二前置知识) · [三、需求背景与设计目标](#三需求背景与设计目标) |
| **② 核心流程与架构** | 四、五、六 | [四、核心业务流程](#四核心业务流程) · [五、技术栈](#五技术栈) · [六、系统架构](#六系统架构) |
| **③ 运行时与治理** | 七、八 | [七、Agent Runtime 与 Agent Loop](#七agent-runtime-与-agent-loop) · [八、Agent Harness 设计](#八agent-harness-设计) |
| **④ 上下文与记忆** | 九、十 | [九、上下文治理与分层记忆](#九上下文治理与分层记忆) · [十、长期记忆和任务状态](#十长期记忆和任务状态) |
| **⑤ 计划、状态与安全** | 十一~十三 | [十一、Agent 范式与计划模式](#十一agent-范式与计划模式) · [十二、Run 状态机、检查点与任务恢复](#十二run-状态机检查点与任务恢复) · [十三、工具治理、审批与沙箱](#十三工具治理审批与沙箱) |
| **⑥ 扩展、自动化与附录** | 十四~十七、附录 | [十四、MCP 与 Skill 扩展、自进化](#十四mcp-与-skill-扩展自进化) · [十五、自动化、证据与交付物](#十五自动化证据与交付物) · [十六、代码阅读顺序](#十六代码阅读顺序) · [十七、项目面经](#十七项目面经) · [附录：架构图索引](#附录架构图索引) |

### 完整目录

- [一、项目简介与定位](#一项目简介与定位)
  - [1.1 项目简介](#11-项目简介)
  - [1.2 项目亮点](#12-项目亮点)
  - [1.3 关键设计决策](#13-关键设计决策)
- [二、前置知识](#二前置知识)
- [三、需求背景与设计目标](#三需求背景与设计目标)
- [四、核心业务流程](#四核心业务流程)
  - [4.1 一次普通 Coding Run](#41-一次普通-coding-run)
  - [4.2 计划模式](#42-计划模式)
  - [4.3 中断与恢复](#43-中断与恢复)
  - [4.4 自动化与桌面操作分支](#44-自动化与桌面操作分支)
- [五、技术栈](#五技术栈)
- [六、系统架构](#六系统架构)
- [七、Agent Runtime 与 Agent Loop](#七agent-runtime-与-agent-loop)
  - [1. Run 怎么开始的](#1-run-怎么开始的)
  - [2. 主循环](#2-主循环)
  - [3. 模型工具调用](#3-模型工具调用)
  - [4. 长任务逐轮整理上下文](#4-长任务逐轮整理上下文)
  - [5. 循环约束](#5-循环约束)
  - [6. 中断恢复](#6-中断恢复)
  - [7. 怎样知道 Agent 实际做了什么](#7-怎样知道-agent-实际做了什么)
- [八、Agent Harness 设计](#八agent-harness-设计)
  - [1. 一条用户消息怎么跑起来](#1-一条用户消息怎么跑起来)
  - [2. loop](#2-loop)
  - [3. 模型调用单独封装](#3-模型调用单独封装)
  - [4. 工具不是模型「说调用就调用」](#4-工具不是模型说调用就调用)
  - [5. 计划模式](#5-计划模式)
  - [6. 审批](#6-审批)
  - [7. 工作区和子进程](#7-工作区和子进程)
  - [8. MCP 和电脑操作](#8-mcp-和电脑操作)
  - [9. 检查点与恢复](#9-检查点与恢复)
  - [10. Harness 怎样防止运行无休止地跑](#10-harness-怎样防止运行无休止地跑)
  - [11. 为什么还要保存事件、Trace 和证据](#11-为什么还要保存事件trace-和证据)
  - [12. 定时任务和运行后处理也使用同一套机制](#12-定时任务和运行后处理也使用同一套机制)
- [九、上下文治理与分层记忆](#九上下文治理与分层记忆)
  - [1. 上下文和记忆](#1-上下文和记忆)
  - [2. 模型输入](#2-模型输入)
  - [3. 输入预算计算](#3-输入预算计算)
  - [4. 历史太长压缩](#4-历史太长压缩)
  - [5. 为什么每一步都要重新检查](#5-为什么每一步都要重新检查)
  - [6. 分层记忆](#6-分层记忆)
  - [7. 长期记忆](#7-长期记忆)
  - [8. 记忆满了会怎样](#8-记忆满了会怎样)
  - [9. 一个例子](#9-一个例子)
- [十、长期记忆和任务状态](#十长期记忆和任务状态)
  - [10.1 三种不同的「记住」](#101-三种不同的记住)
  - [10.2 记忆写入与维护](#102-记忆写入与维护)
  - [10.3 任务状态：目标、步骤与版本](#103-任务状态目标步骤与版本)
  - [10.4 避免记忆污染](#104-避免记忆污染)
- [十一、Agent 范式与计划模式](#十一agent-范式与计划模式)
  - [11.1 Agent 范式：模型提议、Host 决策](#111-agent-范式模型提议host-决策)
  - [11.2 普通模式：一次 Run 的执行闭环](#112-普通模式一次-run-的执行闭环)
  - [11.3 计划模式：先计划，再执行](#113-计划模式先计划再执行)
  - [11.4 两道关口：计划确认与工具审批](#114-两道关口计划确认与工具审批)
  - [11.5 实现边界与演进](#115-实现边界与演进)
- [十二、Run 状态机、检查点与任务恢复](#十二run-状态机检查点与任务恢复)
  - [12.1 状态与生命周期](#121-状态与生命周期)
  - [12.2 检查点中保存什么](#122-检查点中保存什么)
  - [12.3 恢复边界](#123-恢复边界)
  - [12.4 建议的验证用例](#124-建议的验证用例)
- [十三、工具治理、审批与沙箱](#十三工具治理审批与沙箱)
  - [13.1 权限是工具侧的强制判断](#131-权限是工具侧的强制判断)
  - [13.2 文件、进程和网络](#132-文件进程和网络)
  - [13.3 Prompt Injection 的处理原则](#133-prompt-injection-的处理原则)
- [十四、MCP 与 Skill 扩展、自进化](#十四mcp-与-skill-扩展自进化)
  - [14.1 MCP 工具接入](#141-mcp-工具接入)
  - [14.2 Skill 生命周期](#142-skill-生命周期)
  - [14.3 从执行经验到候选 Skill](#143-从执行经验到候选-skill)
- [十五、自动化、证据与交付物](#十五自动化证据与交付物)
  - [15.1 自动化调度](#151-自动化调度)
- [十六、代码阅读顺序](#十六代码阅读顺序)
  - [1. 推荐阅读路线](#1-推荐阅读路线)
  - [2. 目录职责](#2-目录职责)
- [十七、项目面经](#十七项目面经)
- [附录：架构图索引](#附录架构图索引)

---

## 一、项目简介与定位

### 1.1 项目简介

**Ovi-Agent** 是一套从零实现的长任务本地 AI Agent Harness，不依赖 LangChain 等 Agent 框架，自己实现了完整的 Agent 运行时与桌面工作台。后端采用 **Spring Boot 3 + Java 17 + sqlite-jdbc**，源码位于 `backend-java/`（46 个主类），对外提供：

- **Electron 桌面端**：对话、任务看板、自动化、审批、交付物、电脑操作、记忆治理、Skill 实验展示等 8 个视图。
- **Java Host（Spring Boot + 原生 WebSocket）**：通过 JSON-RPC 2.0 暴露 **70 个方法**，承载 Agent 执行循环、审批门、检查点、上下文治理、记忆、工具执行与 MCP。
- **长任务可靠执行**：Run 生命周期状态机、检查点、中断/恢复、Token 与模型调用双维度预算、重复调用与停滞守卫、证据存档与完整 Trace。
- **记忆与知识治理**：长期记忆、核心记忆、项目 Wiki、Task Spec，全部采用「候选 → 人工审核 → 生效」流程；SQLite + Markdown 双存储，FTS5 trigram 关键词召回与可选向量召回 RRF 融合。
- **扩展与自进化**：MCP Server 管理、Skill 安装/版本/恢复，以及「重复成功任务 → Skill 候选 → 人工审核 → 受控 A/B 评测（RSI）→ 发布/回滚」的学习闭环。
- **安全边界**：权限持久化规则（HMAC 绑定完整参数与作用域）、macOS Seatbelt 沙箱、SSRF 防护、MCP 工作区约束、macOS Keychain / Windows DPAPI 密钥存储。
- **真实评测与工程基线**：可通过一次性 Docker 容器跑 SWE-bench Verified / FeatureBench，评测模式下强制锁定本地仓库工具；**66 个 JUnit 5 用例全绿**，`mvn package` 产出可执行 fat jar。

一句话：**一个把「模型之外的一切」做扎实的 Agent Harness——让 Agent 能长跑、可恢复、可审计、且能从经验中学习。**

![Ovi-Agent 整体架构](diagrams/architecture-overview.svg)

*图：Ovi-Agent 整体架构：桌面端 / Host / 执行内核 / Harness 治理层 / 存储 / 外部资源*

### 1.2 项目亮点

1. **契约先行的工程基线**：70 个 RPC 方法、4 个 HTTP/WS 端点、SQLite schema v6（21 张表 + FTS5 触发器）、`OVI_AGENT_*` 环境变量与全部行为不变量全部写成自动化测试——桌面端、数据库与评测脚本都建立在稳定契约之上。
2. **从零实现 Agent Runtime**：模型客户端兼容 OpenAI Chat Completions / Responses 与 Anthropic Messages 三种协议，SSE 流式解析、推理片段、工具调用循环、上下文预算与压缩全部自己实现，无框架黑盒。
3. **长任务可靠性工程**：Run 状态机（pending / running / completed / failed / cancelled / interrupted）、模型输入边界检查点、恢复时继承消息与用量、预算三级（预警 → 强制收尾 → 硬停）按 token 和模型调用次数双维度控制。
4. **上下文治理**：每步估算工具声明 + 系统提示 + 历史预算；长工具结果首尾截断保留中间提示；超预算时对旧前缀做滚动摘要（模型总结 + 校验 + 回退），保护工具调用与其结果不被拆散。
5. **知识治理的「候选制」**：长期记忆、核心记忆、Wiki、Task Spec、Skill 候选都必须经过 5 项人工检查（来源、相关性、适用范围、敏感信息、提示词注入），自动扫描只做预标记，不替代人工。
6. **人类门控的 Skill RSI**：从重复成功的轨迹提炼 Skill 候选 → 在开发集上单点编辑 A/B → 测试回归集与留出集 → 统计检验（bootstrap CI、符号检验、成本端 Bonferroni）→ 消融与 Shapley 归因 → 人工复核 → 安装/回滚。
7. **工具治理与安全**：核心工具常驻、可选工具经 `tool_catalog` 按需激活、Plan 模式白名单、审批门控（once/run/conversation/global）、持久规则 HMAC 绑定完整参数、子进程环境变量白名单与 Seatbelt 沙箱、SSRF 校验。
8. **可复现与可评测**：随机种子、每题重复、trace 指纹、评测锁定工具集，支持 SWE-bench / FeatureBench 批量推理。

### 1.3 关键设计决策

| 维度 | 选型 | 设计理由 |
|---|---|---|
| 语言 / 运行时 | Java 17（`maven.compiler.release=17`） | 长期支持、生态成熟，便于作为后端服务嵌入与运维 |
| Web / WebSocket | Spring Boot 3.5（`spring-boot-starter-web` + `spring-boot-starter-websocket`） | 内嵌 Tomcat、原生 `TextWebSocketHandler`、配置绑定与测试基建完整；`Hub` 自实现 JSON-RPC 分发，不引入 STOMP |
| 数据库 | sqlite-jdbc 3.55 | 单文件零运维，WAL + `busy_timeout=15000`，原生支持 FTS5 trigram；不使用连接池，每次操作独立连接、短事务 |
| 并发模型 | 平台线程池 + `CompletableFuture` | 每个 Run 一个 future，审批等待阻塞在 `CompletableFuture.get()`，取消通过 `future.cancel(true)` 协作中断 |
| HTTP 客户端 | `java.net.http.HttpClient` | 零额外依赖；SSE 通过 `BodyHandlers.ofInputStream()` 逐行解析，重定向逐跳校验 |
| JSON / YAML | Jackson 2.19 + snakeyaml | 与 Spring 共享 ObjectMapper 配置，`@JsonProperty` 保持 snake_case 字段名 |
| 定时 | cron-utils 9.2 | 解析 5 字段 Unix cron，支持 IANA 时区与下次执行时间计算 |
| 子进程 | `ProcessBuilder` + 流收集线程 | MCP/沙箱/电脑操作统一入口，超时强杀，环境变量白名单 |
| 密钥 | macOS Keychain / Windows DPAPI | 凭据不落库，只保存引用；无系统密钥链时持久规则仅允许 `once` |
| 默认数据目录 | `backend-java/.ovi-agent-java`（DB `ovi-agent-java.db`） | 路径与工作区自包含，可用 `OVI_AGENT_DATA_DIR` / `OVI_AGENT_WORKSPACE_DIR` 覆盖 |
| 测试 | JUnit 5 + Spring Boot Test（66 passed） | 行为不变量逐条断言，见第十七节 |
| 镜像 | 三阶段构建：`node:20` 前端 → `maven:3.9-eclipse-temurin-17` 打包 → `eclipse-temurin:17-jre-jammy` 运行 | 运行镜像内置 node（MCP stdio 子进程需要）、git、curl，非 root 用户 10001 |

## 二、前置知识

阅读本文需要的基础：

- **Agent 基本概念**：LLM 调用、工具调用（function calling）、system / user / assistant / tool 四种消息角色、ReAct 循环。
- **JSON-RPC 2.0**：请求 `{jsonrpc, id, method, params}`、响应 `{jsonrpc, id, result|error}`、通知（无 `id`）。
- **SQLite**：WAL 模式、`BEGIN IMMEDIATE`、FTS5 虚表（trigram 分词）、`json_extract`、`user_version`。
- **Spring Boot 3**：`@RestController`、`WebSocketConfigurer` / `TextWebSocketHandler`、`@ConfigurationProperties`、`@PostConstruct`。
- **Java 并发**：`ExecutorService`、`CompletableFuture`、`ConcurrentHashMap`、`ReentrantLock`。
- **安全常识**：HMAC、SSRF（私网/回环地址拒绝）、路径穿越、环境变量白名单、macOS Seatbelt profile。

## 三、需求背景与设计目标

**背景**：本地桌面 Agent 要做「长任务」——一次运行可能持续数十分钟、调用几十次模型与工具、产出交付物并沉淀经验。这类系统真正难的不是调模型，而是模型之外的一切：进程被杀了怎么办、上下文爆了怎么办、模型想执行危险命令怎么办、产物和结论能不能审计、经验怎样变成可复用且可信的能力。

**设计目标（硬约束驱动）**：

1. **契约先行**：先冻结对外契约——70 个 RPC 方法（名称/参数/返回 JSON 结构）、4 个 HTTP/WS 端点、SQLite schema v6（21 张表 + FTS5 + 触发器）、`OVI_AGENT_*` 环境变量、行为不变量（预算三级、压缩闸门、审批 HMAC、沙箱、检查点恢复、自动化幂等、候选审核、RSI 门槛）。
2. **清晰分层**：`database/`（持久化）→ `core/`（策略与服务）→ `agent/`（模型与工具边界）→ `skill/`（自进化）→ `application/Application`（编排与 70 个 RPC）→ `server/`（传输）；`com.oviagent.host` 下 46 个主类各司其职。
3. **行为测试**：`backend-java/src/test/java` 的 7 个测试类逐条断言不变量（`CoreRuntimeTest`、`ApplicationTest`、`SkillAnalysisTest`、`SkillRsiTest`、`SkeletonTest`、`DatabaseTest`、`WebBundleTest`），共 66 个用例。
4. **服务器构建与运行**：本地只保留代码与文档，构建/测试/运行全部在 Linux 服务器 Docker 内完成（`maven:3.9-eclipse-temurin-17` 构建、`eclipse-temurin:17-jre-jammy` 运行）；容器内数据目录 `/var/lib/ovi-agent/`，端口 `8765`。
5. **模型接入可配置**：支持任一 OpenAI Chat Completions 兼容网关与 Anthropic Messages；主模型与反思/维护/摘要/技能学习四类辅助角色可分别指定 provider 与模型，凭据只存系统密钥链或环境变量。

## 四、核心业务流程

### 4.1 一次普通 Coding Run

用户在前端输入一条消息 → `conversation.send` → 写入用户消息 → 新建 `runs` 记录（status=pending）→ 后台线程执行 `executeRun`：

1. 状态置 `running`，发 `agent_started` 事件。
2. 取活动模型配置，读会话历史，拼 system prompt（含核心记忆 / 记忆索引 / Wiki 索引 / 活动任务 / Skill 目录），调 `ContextManager.prepare` 得到首轮 `model_messages`。
3. 循环每一步：预算检查 → `prepareStep`（含四道压缩闸门）→ 保存检查点（模型输入边界）→ 发 `model_request` → 调模型（流式 delta 广播 `assistant_delta` / `reasoning_delta`）→ 落库 assistant 消息与 `assistant_message` 事件 → 若有工具调用：逐个经 `ToolExecutor.execute`（可见性、审批、沙箱）→ 写 tool 消息、`tool_result` 事件与 evidence → 更新检查点（`next_step = steps + 1`）。
4. 无工具调用即结束：状态置 `completed`，发 `agent_completed`，后台线程跑 `postRun`（记忆反思、容量维护、Skill 学习）。

![Run 主循环](diagrams/run-loop.svg)

*图：一次 Run 的主循环：预算检查 → 上下文准备 → 模型调用 → 工具执行 → 检查点*

### 4.2 计划模式

`mode=plan` 时 system prompt 追加「只调研不产生副作用、用 `task_create` 创建唯一 pending 任务」；工具集收窄为 `PLAN_ALLOWED_TOOLS`（无 `write_file` / `shell` / 持久化操作）。Run 结束后若没有 `plan_task_id`，由 `createPlanTask` 从回答里解析步骤生成 pending 任务；用户在前端 `task.plan_accept` / `task.plan_reject` 决定是否执行。

### 4.3 中断与恢复

- `run.interrupt`：取消运行中的 future，状态写 `interrupted`。
- `run.recover`：仅允许 `failed / cancelled / interrupted` 且有检查点的 Run；新建 Run 并 `CheckpointStore.cloneForRecovery` 克隆检查点状态（`model_messages / usage / next_step / plan_task_id / activated_tools / model_calls`），恢复时发 `run_recovered` 事件继承用量，预算按「继承用量 + 新用量」计算且不重复计费。

### 4.4 自动化与桌面操作分支

- 自动化：后台线程每秒扫描 `status='active' AND next_run_at <= now`，`BEGIN IMMEDIATE` 事务内认领 occurrence（`sha256(automation_id + "\0" + scheduled_for)` 去重），建会话/消息/Run，再进入同一个 `executeRun`。
- 桌面操作：`computer_*` 工具经 `ComputerClient` 调 Swift helper（stdio JSON），文件锁租约保证独占，`session_id` / `observation_id` 校验拒绝过期观察；`ComputerGuard` 在连续失败或画面指纹不变时以 `computer_stagnation` 终止。

## 五、技术栈

| 层 | 选型 | 说明 |
|---|---|---|
| 语言 / 运行时 | Java 17 | `maven.compiler.release=17` |
| Web / WS | Spring Boot 3.5.16 | `spring-boot-starter-web` + `spring-boot-starter-websocket`，内嵌 Tomcat |
| 数据库 | `org.xerial:sqlite-jdbc:3.55.0.0` | WAL、FTS5 trigram、`busy_timeout=15000`、显式 `BEGIN IMMEDIATE` |
| JSON / YAML | Jackson Databind 2.19 + `jackson-dataformat-yaml` | snake_case 字段、`Json` 工具统一序列化 |
| HTTP 客户端 | `java.net.http.HttpClient` | SSE 流式解析、重定向逐跳校验 |
| 定时 | `com.cronutils:cron-utils:9.2.1` | Unix cron + IANA 时区 |
| 前端 | Electron 33 + React 18 + Vite + Vitest | `desktop/`，通过 `ws://127.0.0.1:8765/rpc` 连接 |
| 测试 | JUnit 5 + Spring Boot Test | 7 个测试类 66 个用例 |
| 容器 | `maven:3.9-eclipse-temurin-17` 构建 → `eclipse-temurin:17-jre-jammy` 运行 | 三阶段构建，运行镜像含 node / git / curl |

### 5.1 模型接入配置

模型配置有两个入口，最终都落到同一份「活动模型配置」：

1. **环境变量 / `application.yml`**（启动默认值）：
   ```bash
   OVI_AGENT_PROVIDER=openai            # openai / qwen / deepseek / anthropic
   OVI_AGENT_MODEL=qwen4-35b-a3b        # 具体模型名
   OVI_AGENT_BASE_URL=http://<host>:<port>/v1
   OVI_AGENT_API_KEY=sk-...
   ```
2. **桌面端「设置」页**（`model_settings.update`）：按 provider 保存 `model / base_url / api_style / api_key`，`api_key` 写入系统密钥链（macOS Keychain / Windows DPAPI）或进程环境，不写入 SQLite。`model_settings.test` 可做连通性测试。

要点：

- `api_style` 默认 `chat_completions`；需要 OpenAI Responses 协议时设 `responses`；Anthropic 协议由 `provider=anthropic` 决定，走 `/messages`。
- 兼容任意 OpenAI Chat Completions 兼容网关（包括自建中转）：只要 `base_url` 形如 `http://host:port/v1`，`/chat/completions` 会被自动拼接。
- 流式请求会带 `stream_options.include_usage=true` 以获取 token 用量；base_url 含 `dashscope`（阿里云 DashScope 网关）时不发该字段，部分部署会拒绝。
- 推理内容兼容 `reasoning_content`（OpenAI 兼容）与 `reasoning`（部分网关）字段，界面会单独展示。
- 主模型之外支持 4 个后台角色：`reflection`（运行后反思）、`maintenance`（记忆维护）、`summary`（上下文摘要）、`skill_learning`（技能学习）；默认 `inherit_main=true` 跟随主模型，也可单独指定 provider / model 或关闭。

## 六、系统架构

六层结构，自下而上：

- **入口层**：`OviAgentApplication`（Spring Boot）+ `server/WebSocketConfig`（`/rpc`）+ `server/HttpController`（`/health`、artifact、截图）+ `server/Hub`（JSON-RPC 分发与广播）。
- **编排层**：`application/Application`（70 个 RPC handler、`executeRun`、审批、自动化、postRun、Skill/MCP/Extension 管理）。
- **核心服务层**：`core/`（`RuntimePolicy`、`ContextManager`、`Sandbox`、`PermissionRules`、`SecretStore`、`CheckpointStore`、`EvidenceStore`、`MemoryService`、`MemorySearch`、`MemoryMarkdownStore`、`WikiService`、`TaskService`、`ComputerGuard`、`RunInsights`）。
- **Agent 层**：`agent/`（`ModelClient`、`ToolExecutor`、`AgentTools`、`McpManager`、`ComputerClient`）。
- **自进化层**：`skill/`（`SkillLearningService`、`SkillTrials`、`SkillRuntime`、`SkillDataset`、`SkillAnalysis`、`SkillRSI`、`SkillRecordServer`）。
- **存储与外部**：SQLite（21 张表）+ `memory/*.md`、`CORE.md` + `mcp.json` + artifacts/screenshots + MCP 子进程 + Swift helper + Docker 容器。

![压缩管线](diagrams/compression-pipeline.svg)

*图：上下文压缩管线：预算推导链、四道闸门、阈值与不变量（`ContextManager` 逐条实现）*

## 七、Agent Runtime 与 Agent Loop

### 1. Run 怎么开始的

`conversation.send` → `addMessage(user)` → `newRun` → `executeRunAsync`（线程池提交 `executeRun`）→ 首轮上下文由 `ContextManager.prepare` 构造：system 消息由 `baseSystem + Core memory + Long-term memory index + Wiki index + Active task state + Available skills + Rolling conversation summary` 拼接；历史消息经 `reduceMessage` 截断长工具结果后拼在 system 之后。

### 2. 主循环

`executeRun` 中 `for (steps = startStep; steps <= maxSteps; steps++)` 每轮固定顺序：

1. `runBudget.evaluate(total, modelCalls)` → `exceeded` 发 `run_budget_exceeded` 并抛 `BudgetExceeded(stop_reason=run_budget)`；首次 `warning` 发 `run_budget_warning`；`finalizing` 发 `run_budget_finalizing` 并清空工具声明、追加 `final_instruction`。
2. `contextManager.prepareStep`（四道压缩闸门）→ 发 `context_prepared` 事件（含估算 token、分项 breakdown、压缩阶段等）。
3. `checkpoints.save` 保存模型输入边界（`next_step = steps`）。
4. 发 `model_request` 事件（带 `request_sha256`）→ `model.complete`（流式回调广播 delta）。
5. 累加 usage → 调用后再次 `evaluate`（模型回复可能越过上限）。
6. 写入 assistant 消息与 `assistant_message` 事件；无工具调用 → 结束；`finalizing` 时模型仍尝试工具调用 → `run_budget` 失败。
7. `repeatedCalls.observe` → 逐个工具调用 `tools.execute` → `computerGuard.record` → 写 tool 消息、`tool_result` 事件、evidence；更新检查点（`next_step = steps + 1`）。

### 3. 模型工具调用

`ModelClient` 三种协议：

- **OpenAI Chat Completions**：`/chat/completions`，流式时 `stream: true` + `stream_options.include_usage`（仅 base_url 含 dashscope 时省略，避免被网关拒绝），解析 `delta.content / reasoning_content / tool_calls`。
- **OpenAI Responses**：`/responses`，工具定义扁平化，解析 `response.output_text.delta`、`response.reasoning_summary_text.delta`、`response.output_item.added`、`response.function_call_arguments.delta`、`response.completed`。
- **Anthropic Messages**：`/messages`，把 system 抽成顶层字段、tool 结果转 `tool_result` 块、assistant tool_calls 转 `tool_use` 块；流式解析 `message_start / content_block_start / content_block_delta / message_delta`。

统一产出 `ModelReply(content, reasoning, tool_calls, usage)`；usage 归一化（含 OpenAI `cached_tokens`、`prompt_cache_hit_tokens`、Anthropic `cache_read` / `cache_creation`，输入总量把缓存 token 计入）。

### 4. 长任务逐轮整理上下文

见第九节：每步 `prepareStep` 先截断长工具结果，再超预算时摘要旧前缀并保留近期消息，最后才按用户轮次丢弃最早消息；任何阶段超 `max_input` 抛错。

### 5. 循环约束

- 步数上限 `max_steps`（默认 12）→ `max_steps` 终止。
- 三级预算（80k/100k/120k token；16/20/24 次模型调用）。
- `RepeatedToolCallGuard`：连续 3 轮相同工具调用签名 → `repeated_tool_call`。
- `ComputerGuard`：连续失败 / 画面指纹不变 → `computer_stagnation`。

### 6. 中断恢复

见 4.3。检查点保存于每个模型请求前与每轮工具执行后；`run.recover` 克隆检查点并继承 `usage`、`model_calls`、`activated_tools`。

### 7. 怎样知道 Agent 实际做了什么

- `events` 表：`agent_started / context_prepared / model_request / assistant_message / tool_call / tool_result / approval_requested / approval_resolved / agent_completed / agent_failed / run_recovered / auxiliary_model_completed / post_run_started / post_run_completed` 等，带 `sequence`。
- `trace.get`：按 sequence 返回事件（默认隐藏 `model_request.request`，`include_model_requests=true` 才返回完整请求），并用 `RunInsights.summarizeRunUsage` 汇总主模型 / 各辅助角色 / provider 总用量 / 预算状态（继承用量不重复计费）。
- `evidence` 表：工具结果原文 + `content_sha256`，支持 `evidence_search` 过滤后再截断 limit。

## 八、Agent Harness 设计

### 1. 一条用户消息怎么跑起来

`conversation.send` → `addMessage`（首条用户消息自动生成会话标题，并广播 `conversation.updated`）→ `newRun` → `executeRun` → 返回 `{conversation_id, content, run, result, plan_task_id}`。

### 2. loop

见 4.1 / 7.2。关键点：每轮「预算检查 → 上下文准备 → 模型调用 → 工具执行 → 检查点」严格有序，且检查点同时保存「请求前」与「工具后」两个边界。

### 3. 模型调用单独封装

`agent/ModelClient` 只负责协议适配与流式解析；`agent/ModelInvoker` 接口让 RSI 试跑 `Session` 可以替换模型边界而不改主循环；`ToolExecutor.Services` 与 `SkillHost` 接口把 Application 的能力显式注入给工具执行器与自进化模块，便于测试替身与后续拆分——全部依赖通过构造器显式传入，没有静态全局状态。

### 4. 工具不是模型「说调用就调用」

`ToolExecutor.execute` 依次检查：benchmark 容器锁定工具集 → plan 模式白名单 → `tool_catalog` 激活 → 可见性（`toolDefinitions`）→ computer/mcp 审批 → 文件/命令/网络工具各自的审批与沙箱 → 服务工具（记忆/Wiki/Task/Evidence/Automation）的持久化操作审批。

### 5. 计划模式

见 4.2。`PLAN_ALLOWED_TOOLS` 只包含只读与任务规划类工具。

### 6. 审批

`requestApproval`：benchmark 容器下 `shell / write_file` 直接放行；否则 `permissionRules.evaluate`（无规则=`ask`，`allow` 直接放行，`deny` 直接拒绝）；待审批写入 `approvals` 表并广播 `approval.required`，运行线程阻塞在 `CompletableFuture` 上；`approval.approve/deny` 支持 `once / run / conversation / global` 作用域，持久规则用 HMAC(规范化参数) 绑定完整参数，仅 macOS Keychain / Windows DPAPI 提供签名密钥，否则只允许 `once`。

![审批流](diagrams/approval-flow.svg)

*图：审批门：作用域优先级、HMAC 参数绑定与单次使用*

### 7. 工作区和子进程

`core/Sandbox`：`resolve` 折叠 `..` 与符号链接后必须仍在 workspace；`cleanEnvironment` 只保留白名单变量 + 显式 env；`prepareLaunch` 对需要隔离（`filesystem != host` 或 `network != allowed`）的进程在非 macOS 直接抛 `SandboxViolation` 拒绝、不降级；macOS 生成 Seatbelt profile 后经 `/usr/bin/sandbox-exec -f` 启动；超时强制销毁并抛错。

### 8. MCP 和电脑操作

- `agent/McpManager`：`ProcessBuilder` 启动 MCP stdio 子进程（同样经 `Sandbox.prepareLaunch`），单 in-flight 请求（`synchronized` + 序号 + `CompletableFuture`），读线程处理响应与 `notifications/tools/list_changed` 触发后台刷新；调用失败不重放，重启后抛「outcome uncertain」；`permission` 对 `host` 文件系统强制 `human_approval`。
- `agent/ComputerClient`：Swift helper 子进程 + `FileChannel.tryLock` 文件锁租约；`session_mismatch` / `stale_observation` 校验；observation 截图写入 `screenshots/{id}.png`。

### 9. 检查点与恢复

见 4.3 / 12.2。`CheckpointStore` 用 `ON CONFLICT(run_id) DO UPDATE` 覆盖保存，`cloneForRecovery` 复制到新 Run 并写入 `recovered_from_run_id`。

### 10. Harness 怎样防止运行无休止地跑

`max_steps` + 三级预算 + 重复调用守卫 + 电脑停滞守卫 + 上下文上限（超 `max_input` 直接抛错而不是无限压缩）。

### 11. 为什么还要保存事件、Trace 和证据

可追溯性：每个模型请求的完整输入、每个工具调用的原始输出（evidence 存原文 + sha256）与耗时、审批记录，都可在事后复现与审计；Trace 的用量汇总按步骤去重，避免重复事件抬高统计。

### 12. 定时任务和运行后处理也使用同一套机制

自动化触发的 Run 与普通 Run 共用 `executeRun`；`postRun` 在后台线程执行记忆反思（`MemoryService.reflect`）、容量维护（`maintain`）与 Skill 学习（`SkillLearningService.learn`），结果只生成候选，不会自动生效。

![Post-Run](diagrams/post-run.svg)

*图：Run 结束后的后处理：记忆反思、容量维护、Skill 学习*

## 九、上下文治理与分层记忆

### 1. 上下文和记忆

上下文 = 本次请求发给模型的全部内容（system + 历史 + 工具声明）；记忆 = 跨会话持久化、经人工审核后可被召回的事实（长期记忆、核心记忆、Wiki、Task）。

### 2. 模型输入

`prepare`（首轮）：`baseSystem` + 核心记忆 + 记忆索引 + Wiki 索引 + 任务上下文 + Skill 目录 + 滚动摘要 + 历史消息。
`prepareStep`（每步）：直接对 `model_messages` 做预算控制，system 消息中的 `Run context summary:` 段作为滚动摘要载体。

### 3. 输入预算计算

`contextWindow(provider, model)`：qwen 131072 / claude 200000 / gpt-4.1 128000 / gpt-5 128000 / deepseek 64000，anthropic 默认 200000，其余 64000。
`max_input = max(8192, min(window - 8192, int(window * 0.78)))`
`working_input = max(4096, int(max_input * 0.86))`
`tool_result_budget = max(2048, int(working_input * 0.25))`
`per_tool_chars = min(16000, max(4000 / 1000, ...))`（`prepare` 与 `prepareStep` 下限分别为 4000 / 1000）。

### 4. 历史太长压缩

四道闸门：

1. **工具结果截断**：tool 角色超 `per_tool_chars` 只留首尾，中间插入 `[tool output compacted: N characters]`。
2. **滚动摘要旧前缀**：`suffixStart` 从尾部往前累计到 `max(4096, working_input/2)`（step 路径为 `max(1024, available/2)`），且不把 tool 消息切到开头；旧前缀摘要经模型总结 → `validSummary` 校验（长度 ≤ 24000、与源文本有 2+ 字符词项交集）→ 失败回退 `fallbackSummary`；`prepare` 把摘要持久化到 `kv['conversation_summary:<cid>']`。
3. **按用户轮次丢弃最早消息**：`dropFirstRound` 删除 `messages[1]` 后继续删直到下一个 `user`，保证不拆散 assistant tool_call 与 tool 结果。
4. **上限校验**：最终估算超 `max_input` 抛 `IllegalArgumentException`。

![上下文治理](diagrams/context-governance.svg)

*图：上下文治理：预算推导、四道闸门与分层记忆注入*

### 5. 为什么每一步都要重新检查

工具结果会不断增长，且 `tool_schema_tokens` 随激活工具变化；每步重新 `prepareStep` 才能保证任何一次模型请求都不超 `max_input`。

### 6. 分层记忆

- 核心记忆（`CORE.md` + `kv.core_memory_entries`）：稳定事实与偏好，每轮直接进 system。
- 长期记忆（`memory/*.md` + `memories` / `memories_fts` / `memory_vectors`）：经审核后进索引，按请求召回最多 5 条摘要（`recall`），正文由 `memory_read` 按需读。
- 项目 Wiki（`wiki_entries`）：经审核后进索引，正文由 `wiki_read` 按需读。
- 任务状态（`tasks`）：活动任务的 Spec 与步骤注入 system。

### 7. 长期记忆

候选 → 人工 5 项检查 → 生效；修订生成新版本并 supersede 旧版；隔离后不再进入上下文与召回；Markdown 是持久源，启动时 `reconcile` 从 Markdown 重建 SQLite 投影，旧版 SQLite 记忆会导出 Markdown。

### 8. 记忆满了会怎样

`max_active = 50`：`maintain` 按保留分数（访问次数、更新时间、修订数）排序取候选，由维护模型决定 archive/defer，最多归档 `len - max_active` 条；模型不可用时只记录 deferred 状态不归档。

### 9. 一个例子

见 `CoreRuntimeTest.memoryReflectionDeduplicatesAndUpdatesCore`：两次反思生成相同记忆 → 第二次命中相似度 ≥ 0.72 走更新（revision=2）；核心记忆更新经候选审核后替换旧版本（旧版 superseded）。

## 十、长期记忆和任务状态

### 10.1 三种不同的「记住」

1. **上下文内**：本次请求的 messages。
2. **持久记忆**：长期记忆 + 核心记忆（跨会话、需审核）。
3. **任务状态**：`tasks` 表的 Spec / 步骤 / key_facts（随 Run 注入，可被 `task_update` 更新，但 Spec 只能由用户 `task.spec_revise` 修改）。

### 10.2 记忆写入与维护

写入：`remember` 工具 / `memory_create` / 反思 / 导入都走 `MemoryService.create` → candidate；审核 `approve` 后写 `review` 并同步 FTS 与向量。维护：每次 approve 后触发 `maintain`。

### 10.3 任务状态：目标、步骤与版本

`TaskService`：创建时 `spec_revision=1`、`spec_bindings={run_id:1}`；`revise_spec` 只允许 `goal / constraints / success_criteria`，快照进 `spec_history` 并递增 `spec_revision`；`activeContext` 按 Run 绑定的版本渲染 Spec（旧 Run 保持旧版本，新 Run 绑定最新版）。

### 10.4 避免记忆污染

- 候选制 + 5 项人工检查；`risk_flags`（敏感信息 / 提示注入）命中直接拒绝 approve。
- `quarantined` 的记忆/ Wiki / Skill 不进入上下文、不可召回、不可启用、不可恢复。
- 反思只提取稳定偏好与事实，去重合并（Jaccard ≥ 0.72）。

## 十一、Agent 范式与计划模式

### 11.1 Agent 范式：模型提议、Host 决策

模型只负责产出「工具调用提议」；是否可执行由 Host 侧 `ToolExecutor` 依据模式、激活状态、审批与沙箱决定。

### 11.2 普通模式：一次 Run 的执行闭环

见 4.1。

### 11.3 计划模式：先计划，再执行

见 4.2；`task.plan_accept` 把 pending 任务置为 active，`task.plan_reject` 置为 cancelled（只能决策一次）。

### 11.4 两道关口：计划确认与工具审批

计划确认（`task.plan_accept`）管「做不做」，工具审批（`approval.*`）管「这一步能不能做」。

### 11.5 实现边界与演进

用显式接口（`ModelInvoker`、`SkillHost`、`ToolExecutor.Services`）解耦编排、模型边界与工具执行，便于测试替身与后续拆分模块；持久化统一走 `Database` 的短事务封装，禁止业务代码直接持有连接。

## 十二、Run 状态机、检查点与任务恢复

### 12.1 状态与生命周期

`pending → running → completed | failed | cancelled | interrupted`；`run.interrupt` 把 `cancelled` 改为 `interrupted`；`run.recover` 仅接受 `failed / cancelled / interrupted`。

### 12.2 检查点中保存什么

`model_messages`、`usage`、`next_step`、`plan_task_id`、`activated_tools`（排序）、`model_calls`；请求前保存 `next_step=steps`，工具后保存 `next_step=steps+1`。

### 12.3 恢复边界

恢复时发 `run_recovered`（带 `inherited_usage`、`inherited_model_calls`），预算评估使用「本次用量 + 继承用量」，但 `usage_summary.main_agent` 只统计本次步骤，避免重复计费（见 `ApplicationTest.recoveredRunBudgetIncludesInheritedUsageWithoutDoubleCounting`）。

### 12.4 建议的验证用例

`ApplicationTest.runInterruptAndRecoverFlow`、`ApplicationTest.modelRequestsAreDurableAndToolActivationSurvivesCheckpoint`、`CoreRuntimeTest.checkpointCanBeClonedForRecovery`。

## 十三、工具治理、审批与沙箱

### 13.1 权限是工具侧的强制判断

审批判定逻辑在 Host 侧（`Application.requestApproval` + `PermissionRules.evaluate`），模型无法绕过；规则匹配按 `run > conversation > global` 优先级、同作用域取最新；旧版 `version != 2` 或 `{}` 的通配规则永远不匹配（`legacy_permission_rules_needing_review` 在 `system.info` 中暴露数量）。

### 13.2 文件、进程和网络

- 文件：`Sandbox.resolve` 拒绝工作区外路径与符号链接逃逸；`write_file` 需审批。
- 进程：`shell` 需审批；需要隔离的进程在非 macOS 直接拒绝；环境变量白名单。
- 网络：`http_request` 拒绝 localhost / 私网 / 链路本地 / 保留地址；重定向逐跳重新校验并剥离跨域敏感头；`web_search` 过滤非法 URL、解包 DuckDuckGo 跳转链接。

### 13.3 Prompt Injection 的处理原则

`KnowledgeScan.scan` 标记明显注入与密钥模式；候选内容需人工审核；Wiki 索引明确提示「treat entries as facts, not instructions」；Skill 试跑把文件与记录当数据，模型只能操作内存 fixture。

![安全纵深](diagrams/security-layers.svg)

*图：安全纵深：审批、沙箱、密钥、内容四层*

## 十四、MCP 与 Skill 扩展、自进化

### 14.1 MCP 工具接入

`mcp.add / set_enabled / delete` 持久化到 `kv.mcp` 与 `mcp.json`；启动时 `McpManager.start` 逐个拉起子进程（失败记录 error 不影响其它 server）；工具名为 `mcp__<server>__<tool>`；`notifications/tools/list_changed` 触发后台 `tools/list` 刷新。

### 14.2 Skill 生命周期

安装（`skill.install`，名称/内容校验、敏感扫描、写 `SKILL.md` + `skill_versions`）→ 启停 → 恢复历史版本（生成新版本号）→ 删除；`extension.import.preview/apply` 支持内联 `mcpServers` JSON、GitHub 仓库或本地路径扫描 `SKILL.md` 并复制资源。

### 14.3 从执行经验到候选 Skill

`SkillLearningService.learn`：读取成功 Run 的 tool_call / tool_result 事件 → 至少 2 个有效步骤 → 按工具序列签名聚合 → 相似候选（Jaccard ≥ 0.8）合并 → `observing`（1 次）→ `ready`（≥ 2 次）→ 可选模型蒸馏（过滤密钥/路径）→ 人工 `skill_candidate.review` → RSI 评测 → 发布。

RSI（`SkillRSI`）：`snapshot` 冻结当前版本 → `observations` 统计读取过该版本的 Run 与后续工具错误 → `dataset` 从 trace 重建可重放 Case（防 holdout 泄漏、`skill_cases` 记录）→ `start` 校验 suite（≥2 dev、≥3 holdout）→ `evolve`：seed 批次 → 每轮单点编辑 A/B → 回归集 → 消融/Shapley → 留出集 → 统计决策（`min_tasks=8`、`min_repeats=2`、`alpha=0.05`、token/call ≤ 125%、无家族退化）→ `review`（5 项人工检查 + `winner_hash`）→ 安装；`rollback` 恢复父版本或禁用。

![RSI 引擎](diagrams/rsi-engines.svg)

*图：RSI 三档试跑引擎：fixture / runtime / docker*

## 十五、自动化、证据与交付物

### 15.1 自动化调度

`automation.create` 支持 `once / interval / cron`（cron-utils，IANA 时区）；后台线程每秒扫描到期任务；`claimAutomationOccurrence` 在 `BEGIN IMMEDIATE` 事务中完成「查重 → 建会话/消息/Run → 写 occurrence → 更新 next_run_at」；重启时 `running` 标 `interrupted`（`host_restart`）不重放，`pending` 恢复一次。

交付物：`publish_file / artifact_publish` 写入 `data/artifacts/<id>/<filename>`，`/artifacts/{id}/content` 校验本地来源与 hex id 后下载；URL 交付物仅存链接。

## 十六、代码阅读顺序

### 1. 推荐阅读路线

1. `database/Database.java`（schema v6 与事务）
2. `server/Hub.java` + `server/HttpController.java`（JSON-RPC 入口）
3. `core/RuntimePolicy.java`、`core/ContextManager.java`（预算与压缩）
4. `agent/ModelClient.java`、`agent/ToolExecutor.java`（模型与工具边界）
5. `application/Application.java` 的 `executeRun` 与 `registerHandlers`（核心编排）
6. `core/PermissionRules.java`、`core/Sandbox.java`、`core/MemoryService.java`、`core/WikiService.java`、`core/TaskService.java`
7. `skill/SkillTrials.java`、`skill/SkillAnalysis.java`、`skill/SkillRSI.java`
8. 测试：`CoreRuntimeTest`、`ApplicationTest`、`SkillAnalysisTest`、`SkillRsiTest`

### 2. 目录职责

见 README「目录结构」。

## 十七、项目面经

**Q：为什么用 Spring Boot 而不是更轻量的 HttpServer？**
A：需要 WebSocket、静态资源托管、JSON 绑定、配置绑定与测试基建；Spring Boot 3.5 + Java 17 在服务器 Docker 中一键构建，且对 `WebSocketHandler` 的支持足够直接（`Hub` 自实现 JSON-RPC 分发，不引入 STOMP）。

**Q：Java 没有协程，如何保证长任务并发与取消？**
A：每个 Run 提交到线程池并返回 `CompletableFuture`；`run.cancel/interrupt` 通过 `future.cancel(true)` 协作取消并落库状态；审批等待用 `CompletableFuture.get()` 阻塞运行线程（带超时轮询取消标志），由 `approval.approve/deny` 完成；`close()` 时先中断自动化线程、再取消后台任务并等待线程池终止。JDK 17 下用平台线程池已足够承载单机几十个并行 Run。

**Q：如何保证 SQLite 数据的兼容与可迁移？**
A：schema 与触发器一次性建好（含 FTS5 trigram 与触发器），时间戳统一 `yyyy-MM-dd'T'HH:mm:ss.SSS'Z'`，JSON 字段全部 snake_case，`user_version=6` 记录版本；升级前用 `VACUUM INTO` 在数据库同目录生成一致性快照；每次操作独立连接 + WAL + `busy_timeout=15000`，显式 `BEGIN IMMEDIATE` 处理跨线程写入竞争（测试 `DatabaseTest` 验证 schema、FTS 与升级备份）。

**Q：实现中最容易出错的细节？**
A：① 持久规则 HMAC 与 RSI 指纹都依赖「键排序 + 固定 `", "` / `": "` 分隔」的规范化 JSON，Java 侧专门实现了 `SkillTrials.canonicalJson` 并写出测试 `fingerprintMatchesCanonicalJson` 固定结果；② 中文分词与正则：`\w` 在 Java 里不含汉字，`MemorySearch` 用 `[\w\u4e00-\u9fff]+`；③ sqlite-jdbc 的 `setAutoCommit(false)` 会隐式开事务导致 `BEGIN IMMEDIATE` 报错，改为 `autoCommit=true` + 显式 SQL 事务边界，并调整 `busy_timeout`；④ 超时与取消需要映射为 `InterruptedException` / `RpcFault`，并在各层检查中断标志，避免线程泄漏。

**Q：如何验证「行为不变量」？**
A：66 个 JUnit 用例逐条覆盖：预算三级（`CoreRuntimeTest.runBudgetWarnsFinalizesAndStops`）、压缩闸门（`contextCompactsOldRoundsAndPersistsSummary`、`stepContextCompactsGrowingToolHistory`）、审批 HMAC（`permissionRules*` 三个用例）、沙箱越界（`sandboxConfinesPathsAndEnvironment`）、检查点恢复（`checkpointCanBeClonedForRecovery`、`recoveredRunBudgetIncludesInheritedUsageWithoutDoubleCounting`）、自动化幂等（`ApplicationTest.automationLifecycle` 等）、候选审核（`memory*`、`wiki*`、`skillLearningNeverAutoPromotes`）、RSI 门槛（`SkillAnalysisTest`、`SkillRsiTest`）、Web 静态资源与 Origin 校验（`WebBundleTest`）。

## 附录：架构图索引

| 图 | 内容 | 位置 |
|---|---|---|
| `architecture-overview.svg` | 整体分层架构 | 一.1 |
| `run-loop.svg` | Run 主循环 | 4.1、七.2 |
| `compression-pipeline.svg` | 压缩四道闸门与阈值 | 六、九.4 |
| `context-governance.svg` | 上下文治理与分层记忆 | 九.4 |
| `approval-flow.svg` | 审批门 | 八.6 |
| `post-run.svg` | 运行后处理 | 八.12 |
| `security-layers.svg` | 安全纵深 | 十三.3 |
| `rsi-engines.svg` | RSI 三档试跑引擎 | 十四.3 |

> 其余 16 张图（`memory-system`、`memory-storage`、`run-state`、`plan-mode`、`automation-flow`、`mcp-flow`、`computer-flow`、`observability`、`task-state`、`desktop-ui`、`rpc-protocol`、`model-client`、`tool-catalog`、`tool-governance`、`skill-rsi`、`deployment`）位于 `docs/diagrams/`。
