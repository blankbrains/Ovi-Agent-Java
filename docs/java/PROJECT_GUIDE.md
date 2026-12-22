# Ovi-Agent 长任务自进化桌面 AI Agent Harness

> 这份文档面向第一次接触本项目的读者，按「定位与概念 → 设计取舍 → 代码实现」的顺序组织，名词第一次出现时给出解释并配对应图示。建议先读第一、二章建立概念，再读第六至八章理解整体结构，随后按第四、九至十五章逐个模块深入，第十六至十八章用于复习与面试。
>
> 全文配 **30 张彩色分层架构图**（`docs/diagrams/*.svg`，每张图下方附说明文字），其中 6 张是系统总览图（`beginner-*.svg`）。
>
> 关键机制在讲解的正文位置直接附上**核心源码节选**（标注 `com.oviagent.host.<包>.<类>`，只保留主干、`...` 表示省略），覆盖执行循环、三级预算、上下文压缩、模型流式调用、工具门禁、审批 HMAC、沙箱、检查点恢复、记忆检索与审核、自动化幂等认领、Skill RSI 统计门槛。
>
> 技术栈：Java 17、Spring Boot 3.5、sqlite-jdbc、SQLite schema v6（21 张表 + FTS5）、Electron 桌面端。
>
> 正文的关键小节末尾附有「**面试中怎么讲**」口述稿，可直接用于面试回答技术选型与设计思路；全文共 37 段。

## 目录

### 按模块顺序跳转

| 模块 | 章节 | 直达 |
|---|---|---|
| **① 入门与背景** | 一、二、三 | [一、项目简介](#一项目简介) · [二、前置知识（名词解释）](#二前置知识名词解释) · [三、需求背景与设计目标](#三需求背景与设计目标) |
| **② 核心流程与架构** | 四、五、六 | [四、核心业务流程](#四核心业务流程) · [五、技术栈与启动配置](#五技术栈与启动配置) · [六、系统架构](#六系统架构) |
| **③ 运行时与治理** | 七、八 | [七、Agent Runtime 与 Agent Loop](#七agent-runtime-与-agent-loop) · [八、Agent Harness 设计](#八agent-harness-设计) |
| **④ 上下文与记忆** | 九、十 | [九、上下文治理与分层记忆](#九上下文治理与分层记忆) · [十、长期记忆和任务状态](#十长期记忆和任务状态) |
| **⑤ 计划、状态与安全** | 十一~十三 | [十一、Agent 范式与计划模式](#十一agent-范式与计划模式) · [十二、Run 状态机、检查点与任务恢复](#十二run-状态机检查点与任务恢复) · [十三、工具治理、审批与沙箱](#十三工具治理审批与沙箱) |
| **⑥ 扩展、自动化与附录** | 十四~十八、附录 | [十四、MCP 与 Skill 扩展、自进化](#十四mcp-与-skill-扩展自进化) · [十五、自动化、证据与交付物](#十五自动化证据与交付物) · [十六、代码阅读顺序](#十六代码阅读顺序) · [十七、技术选型与权衡](#十七技术选型与权衡) · [十八、项目面经](#十八项目面经) · [附录：架构图索引](#附录架构图索引) |

### 完整目录

- [一、项目简介](#一项目简介)
  - [1.1 Ovi-Agent 是什么](#11-ovi-agent-是什么)
  - [1.2 系统全景：一次请求的完整生命周期](#12-系统全景一次请求的完整生命周期)
  - [1.3 核心名词](#13-核心名词)
  - [1.4 项目亮点](#14-项目亮点)
  - [1.5 关键设计决策](#15-关键设计决策)
- [二、前置知识（名词解释）](#二前置知识名词解释)
  - [2.1 Agent 与 Harness 的区别](#21-agent-与-harness-的区别)
  - [2.2 工具调用、流式输出、JSON-RPC](#22-工具调用流式输出json-rpc)
  - [2.3 上下文、Token、记忆、任务状态](#23-上下文token记忆任务状态)
  - [2.4 检查点、审批、沙箱、MCP、Skill](#24-检查点审批沙箱mcpskill)
- [三、需求背景与设计目标](#三需求背景与设计目标)
- [四、核心业务流程](#四核心业务流程)
  - [4.1 一次普通 Coding Run](#41-一次普通-coding-run)
  - [4.2 计划模式](#42-计划模式)
  - [4.3 中断与恢复](#43-中断与恢复)
  - [4.4 自动化与桌面操作分支](#44-自动化与桌面操作分支)
- [五、技术栈与启动配置](#五技术栈与启动配置)
  - [5.1 技术栈总表](#51-技术栈总表)
  - [5.2 从零启动：三步走](#52-从零启动三步走)
  - [5.3 模型接入配置](#53-模型接入配置)
  - [5.4 环境变量全表](#54-环境变量全表)
  - [5.5 数据目录与文件布局](#55-数据目录与文件布局)
- [六、系统架构](#六系统架构)
  - [6.1 六层结构与数据表](#61-六层结构与数据表)
  - [6.2 70 个 RPC 方法地图](#62-70-个-rpc-方法地图)
- [七、Agent Runtime 与 Agent Loop](#七agent-runtime-与-agent-loop)
  - [1. Run 的创建流程](#1-run-的创建流程)
  - [2. 主循环](#2-主循环)
  - [3. 模型工具调用](#3-模型工具调用)
  - [4. 长任务逐轮整理上下文](#4-长任务逐轮整理上下文)
  - [5. 循环约束](#5-循环约束)
  - [6. 中断恢复](#6-中断恢复)
  - [7. 可观测性：事件、Trace 与证据](#7-可观测性事件trace-与证据)
- [八、Agent Harness 设计](#八agent-harness-设计)
  - [1. 一条用户消息的处理流程](#1-一条用户消息的处理流程)
  - [2. 循环结构](#2-循环结构)
  - [3. 模型调用单独封装](#3-模型调用单独封装)
  - [4. 工具执行的准入检查](#4-工具执行的准入检查)
  - [5. 计划模式](#5-计划模式)
  - [6. 审批](#6-审批)
  - [7. 工作区和子进程](#7-工作区和子进程)
  - [8. MCP 和电脑操作](#8-mcp-和电脑操作)
  - [9. 检查点与恢复](#9-检查点与恢复)
  - [10. 防止运行失控的几道防线](#10-防止运行失控的几道防线)
  - [11. 事件、Trace 与证据的用途](#11-事件trace-与证据的用途)
  - [12. 定时任务和运行后处理也使用同一套机制](#12-定时任务和运行后处理也使用同一套机制)
- [九、上下文治理与分层记忆](#九上下文治理与分层记忆)
  - [1. 上下文和记忆](#1-上下文和记忆)
  - [2. 模型输入](#2-模型输入)
  - [3. 输入预算计算](#3-输入预算计算)
  - [4. 历史太长压缩](#4-历史太长压缩)
  - [5. 每步重新检查的必要性](#5-每步重新检查的必要性)
  - [6. 分层记忆](#6-分层记忆)
  - [7. 长期记忆](#7-长期记忆)
  - [8. 记忆容量维护](#8-记忆容量维护)
  - [9. 完整示例](#9-完整示例)
- [十、长期记忆和任务状态](#十长期记忆和任务状态)
  - [10.1 三种持久化层次](#101-三种持久化层次)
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
  - [12.2 检查点字段](#122-检查点字段)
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
  - [15.2 证据与交付物](#152-证据与交付物)
- [十六、代码阅读顺序](#十六代码阅读顺序)
  - [1. 推荐阅读路线](#1-推荐阅读路线)
  - [2. 目录职责](#2-目录职责)
- [十七、技术选型与权衡](#十七技术选型与权衡)
  - [17.1 选型前提](#171-选型前提)
  - [17.2 存储与检索：SQLite 而不是独立数据库或向量库](#172-存储与检索sqlite-而不是独立数据库或向量库)
  - [17.3 进程间通信：WebSocket + JSON-RPC 2.0](#173-进程间通信websocket--json-rpc-20)
  - [17.4 后端框架与并发模型](#174-后端框架与并发模型)
  - [17.5 模型接入：三种协议自实现，不依赖 SDK 或 LangChain](#175-模型接入三种协议自实现不依赖-sdk-或-langchain)
  - [17.6 工具治理：常驻 + 按需激活，而不是全量暴露](#176-工具治理常驻--按需激活而不是全量暴露)
  - [17.7 上下文压缩：四道闸门，而不是只截断或只丢历史](#177-上下文压缩四道闸门而不是只截断或只丢历史)
  - [17.8 审批与沙箱：HMAC 绑定完整参数 + macOS Seatbelt](#178-审批与沙箱hmac-绑定完整参数--macos-seatbelt)
  - [17.9 检查点恢复与自动化幂等](#179-检查点恢复与自动化幂等)
  - [17.10 Skill RSI：统计门槛 + 人工门控](#1710-skill-rsi统计门槛--人工门控)
  - [17.11 前端：Electron + 事件驱动刷新](#1711-前端electron--事件驱动刷新)
  - [17.12 备选方案速查](#1712-备选方案速查)
  - [17.13 开发过程中的经验](#1713-开发过程中的经验)
- [十八、项目面经](#十八项目面经)
- [附录：架构图索引](#附录架构图索引)

---

## 一、项目简介

### 1.1 Ovi-Agent 是什么

**Ovi-Agent 是一个从零实现的长任务本地 AI Agent Harness**，由三个部分组成：

- **Electron 桌面端**（`desktop/`）：用户界面，包含 8 个视图——对话、运行、自动化、审批、交付物、电脑、记忆、设置。
- **Java Host**（`backend-java/`，Spring Boot 3 + Java 17）：执行进程，通过 **WebSocket + JSON-RPC 2.0** 暴露 **70 个方法**，负责 Agent 执行循环、审批、检查点、上下文治理、记忆、工具执行与 MCP。
- **SQLite 数据库**（`backend-java/.ovi-agent-java/ovi-agent-java.db`）：保存会话、消息、Run、事件、记忆、审批、技能，是系统唯一的事实来源。

它提供模型之外的能力：**工具调用**（读文件、写文件、执行命令、联网搜索）、**长任务执行**（多轮循环、中断后可恢复）、**操作安全**（敏感操作先审批、路径沙箱、环境变量白名单）、**经验复用**（重复成功的做法整理为 Skill）。这些能力的共同前提是：模型只负责提议，是否执行由 Host 决定。

![Ovi-Agent 整体架构](diagrams/architecture-overview.svg)

*图：Ovi-Agent 整体架构：桌面端 / Host / 执行内核 / Harness 治理层 / 存储 / 外部资源*

### 1.2 系统全景：一次请求的完整生命周期

> 用户在桌面端发送消息 → 前端通过 WebSocket 发出 RPC 请求 → Host 创建 Run 记录 → 后台循环「查预算 → 准备上下文 → 存检查点 → 调模型 → 执行工具」→ 模型不再调用工具时结束 → 结果流式推回前端。

![系统全景：组件、生命周期与核心词汇](diagrams/beginner-map.svg)

*图：系统全景：一次请求的生命周期、两个进程与一个数据库、8 个核心名词*

### 1.3 核心名词

| 名词 | 含义 | 类比 |
|---|---|---|
| **Run** | 一次完整的「用户请求 → 模型多轮 → 最终回答」执行记录 | 一次订单：下单、处理、完成 |
| **Tool Call**（工具调用） | 模型提议调用某个工具（如 `list_files`），由 Host 决定是否执行 | 员工申请使用设备，需主管批准 |
| **Checkpoint**（检查点） | 执行到某一步时的状态快照，用于中断后恢复 | 存档：中断后从存档点继续 |
| **Approval**（审批） | 写文件、执行命令等敏感操作执行前需人工允许 | 大额转账的二次确认 |
| **Context**（上下文） | 本次发给模型的全部内容：系统提示 + 记忆 + 历史 + 工具声明 | 一份交接文档 |
| **Memory**（记忆） | 跨会话保存、经人工审核后才会被使用的长期事实 | 通讯录：写入需审核 |
| **MCP** | 让外部工具服务以子进程方式接入的标准协议 | 标准接口，接入外部设备 |
| **RSI** | Skill 通过 A/B 评测自动改进的机制，发布前必须人工复核 | 临床试验：小规模对比有效后才批准 |

### 1.4 项目亮点

1. **从零实现 Agent Runtime**：模型客户端兼容 OpenAI Chat Completions / Responses 与 Anthropic Messages 三种协议，流式输出、推理片段、工具调用循环、上下文预算与压缩均为自行实现，不依赖框架封装。
2. **长任务可靠性工程**：Run 状态机（pending / running / completed / failed / cancelled / interrupted）、模型输入边界检查点、恢复时继承消息与用量、预算三级（预警 → 强制收尾 → 硬停）按 token 和模型调用次数双维度控制。
3. **上下文治理**：每步估算工具声明 + 系统提示 + 历史预算；长工具结果首尾截断保留中间提示；超预算时对旧前缀做滚动摘要（模型总结 + 校验 + 回退），保护工具调用与其结果不被拆散。
4. **知识治理的「候选制」**：长期记忆、核心记忆、Wiki、Task Spec、Skill 候选都必须经过 5 项人工检查（来源、相关性、适用范围、敏感信息、提示词注入），自动扫描只做预标记，不替代人工。
5. **人类门控的 Skill RSI**：从重复成功的轨迹提炼 Skill 候选 → 在开发集上单点编辑 A/B → 测试回归集与留出集 → 统计检验（bootstrap CI、符号检验、成本端 Bonferroni）→ 消融与 Shapley 归因 → 人工复核 → 安装/回滚。
6. **工具治理与安全**：核心工具常驻、可选工具经 `tool_catalog` 按需激活、Plan 模式白名单、审批门控（once/run/conversation/global）、持久规则 HMAC 绑定完整参数、子进程环境变量白名单与 Seatbelt 沙箱、SSRF 校验。
7. **可复现与可评测**：随机种子、每题重复、trace 指纹、评测锁定工具集，支持 SWE-bench / FeatureBench 批量推理。
8. **完整工程化**：Electron 桌面端 + 独立置顶审批窗口、Docker Compose 部署、探活健康检查、多平台密钥保护、前后端测试与 lint 全部通过。

> **面试中怎么讲**：如果面试官问“你这个项目技术选型是怎么定的”，我会先说约束：单用户、本机、零运维、要可审计。所以存储用 SQLite 而不是 PostgreSQL 或向量库，通信用 WebSocket + JSON-RPC 而不是 REST 加轮询，模型接入自己实现三种协议而不是套 SDK。每一项我都能说出备选、为什么不选、代价在哪——比如非 macOS 我宁可直接拒绝沙箱，也不降级成无沙箱裸跑。

### 1.5 关键设计决策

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
| 测试 | JUnit 5 + Spring Boot Test（67 passed） | 行为不变量逐条断言，见第十六章第 3 节 |
| 镜像 | 三阶段构建：`node:20` 前端 → `maven:3.9-eclipse-temurin-17` 打包 → `eclipse-temurin:17-jre-jammy` 运行 | 运行镜像内置 node（MCP stdio 子进程需要）、git、curl，非 root 用户 10001 |

## 二、前置知识（名词解释）

> 本章是术语表，后续章节遇到不熟悉的词可回到此处查阅。

### 2.1 Agent 与 Harness 的区别

- **Agent**：调用大模型并根据模型返回决定下一步操作的程序。
- **Harness**（挽具/套件）：套在模型外面的那一整套工程设施——循环、上下文管理、工具执行、权限审批、状态保存、恢复、日志与评测。
- **分工**：模型负责生成内容与工具调用提议，Harness 负责把提议安全、可靠、可恢复地变成行动。
- **意义**：只调用一次 API 的脚本不构成 Harness。Harness 面向**长任务**：运行数十分钟、几十轮工具调用，中途失败可恢复，超出预算能停止，危险操作能被拦截。

### 2.2 工具调用、流式输出、JSON-RPC

- **Function Calling / Tool Calling**：请求中声明可用工具及其参数格式，模型返回结构化调用，如 `{name: "read_file", arguments: {path: "README.md"}}`。模型只负责提议，执行由 Harness 完成。
- **SSE（Server-Sent Events）**：服务器向客户端持续推送文本的 HTTP 技术。模型逐 token 生成，SSE 使前端可以边接收边展示，而不必等待完整响应。
- **WebSocket**：浏览器与服务端之间的双向长连接。请求/响应与服务端主动推送（如审批结果）都通过该连接传输。
- **JSON-RPC 2.0**：一种用 JSON 格式写「远程调用」的约定：请求 `{jsonrpc:"2.0", id, method, params}`，响应 `{jsonrpc:"2.0", id, result|error}`；没有 `id` 的称为通知，用于广播事件。
- **RPC（Remote Procedure Call）**：远程过程调用，即以本地函数调用的形式调用另一个进程中的函数。本项目中调用方是桌面端，被调用方是本机 127.0.0.1 上的 Host 进程。

### 2.3 上下文、Token、记忆、任务状态

- **Token**：模型计费和计长度的单位，大致 1 个英文单词 ≈ 1.3 token，1 个汉字 ≈ 1 token（本项目的估算器更保守：非 ASCII 字符按 1 个 token 算）。
- **上下文窗口**：模型一次最多能看多少 token。qwen 131072、claude 200000、gpt-4.1 128000、deepseek 64000（本项目的映射表）。
- **上下文（Context）**：本次请求实际发给模型的全部内容 = 系统提示 + 核心记忆 + 记忆索引 + Wiki 索引 + 任务状态 + Skill 目录 + 滚动摘要 + 历史消息。
- **记忆（Memory）**：跨会话保存的事实，比如「用户偏好中文回答」。**必须经过人工审核**才会被召回注入上下文。
- **任务状态（Task）**：目标、约束、验收条件、步骤。与记忆不同，它记录执行计划与约束，带版本号。
- **三者的区别**：上下文是单次请求的临时输入，记忆是跨会话的长期档案，任务是当前工作的计划与约束。三者生命周期不同，需要分开管理。

### 2.4 检查点、审批、沙箱、MCP、Skill

- **Checkpoint（检查点）**：执行到某一步时，将当前模型消息、已用 token、下一步序号、已激活工具写入数据库。中断或崩溃后通过 `run.recover` 从检查点继续，无需从头执行。
- **Approval（审批）**：写文件、执行命令、访问外网等有副作用的操作，执行前需人工确认。作用域可选：仅本次（once）、本 Run 内（run）、本会话（conversation）、全局（global）。
- **Sandbox（沙箱）**：限制进程可访问的资源。例如 `shell` 只能在工作区内运行、环境变量只保留白名单；macOS 上另用 Seatbelt 限制文件与网络。**不支持隔离的平台直接拒绝，不退化为无沙箱运行。**
- **MCP（Model Context Protocol）**：让外部工具服务器以子进程方式接入的标准协议。Host 负责启动子进程、发送 JSON-RPC 请求，并把工具暴露给模型。
- **Skill**：用 Markdown 编写的工作流说明（`SKILL.md`），可安装、启停、版本化与恢复。模型仅在需要时通过 `skill_read` 读取正文。
- **RSI（Recursive Skill Improvement）**：Skill 自动改进流程——从重复成功的轨迹提炼候选，在开发集上做 A/B 对比，用统计检验决定是否发布，**最终发布必须人工复核**。

## 三、需求背景与设计目标

**背景**：本地桌面 Agent 的长任务一次运行可能持续数十分钟、调用几十次模型与工具，并产出交付物、积累经验。难点集中在模型之外的环节：

| 问题 | 对应机制 |
|---|---|
| 进程被终止或崩溃 | 检查点 + 恢复 |
| 上下文超出窗口 | 预算 + 四道压缩闸门 |
| 模型请求执行危险命令 | 审批 + 沙箱 |
| 产物与结论需要审计 | 事件 + Trace + 证据 |
| 经验沉淀为可复用且可信的能力 | 候选制 + 人工审核 + RSI |

**设计目标**：

1. **契约先行**：先冻结对外契约——70 个 RPC 方法（名称/参数/返回 JSON 结构）、4 个 HTTP/WS 端点、SQLite schema v6（21 张表 + FTS5 + 触发器）、`OVI_AGENT_*` 环境变量、行为不变量（预算三级、压缩闸门、审批 HMAC、沙箱、检查点恢复、自动化幂等、候选审核、RSI 门槛）。
2. **清晰分层**：`database/`（持久化）→ `core/`（策略与服务）→ `agent/`（模型与工具边界）→ `skill/`（自进化）→ `application/Application`（编排与 70 个 RPC）→ `server/`（传输）；`com.oviagent.host` 下 46 个主类各司其职。
3. **行为测试**：`backend-java/src/test/java` 的 7 个测试类逐条断言不变量（`CoreRuntimeTest`、`ApplicationTest`、`SkillAnalysisTest`、`SkillRsiTest`、`SkeletonTest`、`DatabaseTest`、`WebBundleTest`），共 67 个用例。
4. **可部署**：本地只保留代码与文档，构建/测试/运行在 Linux 服务器 Docker 内完成（`maven:3.9-eclipse-temurin-17` 构建、`eclipse-temurin:17-jre-jammy` 运行）；容器内数据目录 `/var/lib/ovi-agent/`，端口 `8765`。
5. **模型接入可配置**：支持任一 OpenAI Chat Completions 兼容网关与 Anthropic Messages；主模型与反思/维护/摘要/技能学习四类辅助角色可分别指定 provider 与模型，凭据只存系统密钥链或环境变量。

---

## 四、核心业务流程

### 4.1 一次普通 Coding Run

![一次普通 Coding Run 的执行闭环](diagrams/run-loop.svg)

*图：普通 Run 的执行闭环（接收消息 → 预算 → 上下文 → 检查点 → 模型 → 工具 → 完成后处理；下方为防失控守卫）*

以对话页输入「把 `src/A.java` 里的 `TODO` 注释改成正式说明，并运行测试」为例：

1. **前端发送**：桌面端调用 `conversation.send`，参数为 `{conversation_id, content, mode:"normal"}`。
2. **写入消息**：Host 将该消息写入 `messages` 表（`role=user`）；若为会话第一条消息，用前 80 个字自动生成会话标题。
3. **创建 Run**：在 `runs` 表插入一行，`status=pending`，记录 `user_message`。
4. **后台执行**：以 `executeRun` 提交到线程池，状态改为 `running`，广播 `agent_started` 事件。
5. **循环第一步（steps=1）**：
   - **预算检查**：已用 token 与模型调用次数均未超限，继续。
   - **准备上下文**：拼接 system prompt（含记忆、Wiki 索引、任务状态、Skill 目录），将历史消息整理为模型格式，估算 token 数，必要时压缩。
   - **保存检查点**：将当前模型消息、已用 token、下一步序号写入 `checkpoints` 表（`next_step=1`）。
   - **调用模型**：向模型发请求，流式返回的文字实时推送给前端（`assistant_delta` 事件）。
   - **模型返回工具调用**：`read_file`，参数 `{path:"src/A.java"}`。
   - **执行工具**：`ToolExecutor.execute` 依次检查可见性、审批、沙箱，读取文件，结果写成一条 `tool` 消息，同时记录 `tool_call` / `tool_result` 事件与 `evidence` 证据。
   - **更新检查点**：`next_step=2`。
6. **循环第二步（steps=2）**：模型基于文件内容调用 `write_file` 修改注释。`write_file` 需要审批 → 广播 `approval.required` → 界面确认「允许」→ 工具执行成功。
7. **循环第三步（steps=3）**：模型调用 `shell` 运行测试，同样经审批后执行，结果回填。
8. **循环第四步（steps=4）**：模型返回最终回答，**不含工具调用**，循环结束。
9. **收尾**：Run 状态改为 `completed`，广播 `agent_completed`；后台任务运行 `postRun`（记忆反思、容量维护、Skill 学习），只生成**候选**，不会自动生效。

**要点**：模型每轮只输出两类内容之一——最终回答（结束循环）或工具调用（继续循环）。循环完全由 Host 驱动，模型无法绕过 Host 直接访问文件系统。

### 4.2 计划模式

- 系统提示要求只能调研、不能产生副作用；工具白名单排除 `write_file`、`shell`、`memory_create/update` 等。
- 模型在计划模式下必须调用 `task_create` 生成一个 **pending Task**（含步骤、约束、验收条件），由用户在聊天中确认（`task.plan_accept`）或退回（`task.plan_reject`）。
- 若模型没有显式创建任务，Host 会从最终回答的列表行解析步骤创建 pending Task，回答追加「计划已保存，等待你确认后执行」。

### 4.3 中断与恢复

状态流转与恢复边界见 [十二、Run 状态机、检查点与任务恢复](#十二run-状态机检查点与任务恢复)。

- 运行中点击「中断并保存」：`run.interrupt` 取消任务，状态变为 `interrupted`，保留检查点。
- 恢复：`run.recover` 校验 Run 处于 failed / cancelled / interrupted 且存在检查点，创建新 Run（`recovered_from_run_id`），克隆检查点状态：模型消息、累计用量、下一步序号、已激活工具、模型调用次数；新 Run 沿用旧预算继续执行。
- 只有跑到检查点的 Run 才能恢复；模型请求前与每轮工具执行后都会存检查点。

### 4.4 自动化与桌面操作分支

- **自动化**：`automation.create` 支持 once/interval/cron（IANA 时区），后台循环每秒检查到期任务；认领使用 `BEGIN IMMEDIATE` 事务，以 `scheduled_for` 去重；服务重启时已运行的自动化 Run 标记 interrupted、尚未开始的 pending Run 恢复一次。自动化触发的 Run 与普通 Run 共用执行循环。
- **桌面操作**：`computer_*` 工具先 `computer_observe` 获取 observation（截图 + 元素树），再基于元素引用点击/输入/滚动等；除 observe/open_app/focus_app 外必须携带最新 `observation_id`；电脑被文件锁租约独占，Session 校验防止会话串用，异常情况由 `ComputerGuard` 停止运行。

![桌面操作：观察-行动循环与停滞守卫](diagrams/computer-flow.svg)

*图：桌面操作：观察 → 行动循环、独占边界与 ComputerGuard 停滞守卫*

---

## 五、技术栈与启动配置

> **面试中怎么讲**：技术栈是围绕“本地单机、零外部依赖”挑的：后端 Spring Boot 3 加 Java 17，存储就是 SQLite 一个文件，前端 Electron 加 React，流式只走 WebSocket 一条连接。除了模型 API，整个系统不依赖任何外部服务，所以装完就能跑，测试也能离线跑完。

### 5.1 技术栈总表

| 层 | 选型 | 说明 |
|---|---|---|
| 语言 / 运行时 | Java 17 | `maven.compiler.release=17` |
| Web / WS | Spring Boot 3.5.16 | `spring-boot-starter-web` + `spring-boot-starter-websocket`，内嵌 Tomcat |
| 数据库 | `org.xerial:sqlite-jdbc:3.55.0.0` | WAL、FTS5 trigram、`busy_timeout=15000`、显式 `BEGIN IMMEDIATE` |
| JSON / YAML | Jackson Databind 2.19 + `jackson-dataformat-yaml` | snake_case 字段、`Json` 工具统一序列化 |
| HTTP 客户端 | `java.net.http.HttpClient` | SSE 流式解析、重定向逐跳校验 |
| 定时 | `com.cronutils:cron-utils:9.2.1` | Unix cron + IANA 时区 |
| 前端 | Electron 33 + React 18 + Vite + Vitest | `desktop/`，通过 `ws://127.0.0.1:8765/rpc` 连接 |
| 测试 | JUnit 5 + Spring Boot Test | 7 个测试类 67 个用例 |
| 容器 | `maven:3.9-eclipse-temurin-17` 构建 → `eclipse-temurin:17-jre-jammy` 运行 | 三阶段构建，运行镜像含 node / git / curl |

### 5.2 从零启动：三步走

![启动与配置：本地启动步骤与配置优先级](diagrams/beginner-start.svg)

*图：启动与配置：三步走、配置优先级与 8 个常用环境变量*

**第 1 步：安装依赖并运行测试**（在服务器或 Docker 里，不在本机）

```bash
cd backend-java
mvn -B test          # 67 个 JUnit 5 用例
mvn -B package       # 产出 target/ovi-agent-host.jar（可执行 fat jar）
```

**第 2 步：配置模型**（环境变量或桌面端设置页，二选一）

```bash
export OVI_AGENT_PROVIDER=openai                  # openai / qwen / deepseek / anthropic
export OVI_AGENT_MODEL=qwen4-35b-a3b
export OVI_AGENT_BASE_URL=http://<host>:<port>/v1
export OVI_AGENT_API_KEY=sk-...
```

**第 3 步：启动**

```bash
java -jar backend-java/target/ovi-agent-host.jar                  # 默认 127.0.0.1:8765
java -jar backend-java/target/ovi-agent-host.jar --port 8766      # 或 OVI_AGENT_PORT=8766
java -jar backend-java/target/ovi-agent-host.jar chat             # CLI 对话
```

启动后验证：`curl http://127.0.0.1:8765/health` 应返回 `{"status":"ok","provider":...,"model":...,"version":"0.1.0"}`。

### 5.3 模型接入配置

模型配置有两个入口，最终都落到同一份「活动模型配置」：

1. **环境变量 / `application.yml`**（启动默认值）：见上面第 2 步。
2. **桌面端「设置」页**（`model_settings.update`）：按 provider 保存 `model / base_url / api_style / api_key`，`api_key` 写入系统密钥链（macOS Keychain / Windows DPAPI）或进程环境，**不写入 SQLite**。`model_settings.test` 可做连通性测试。

配置要点：

- `api_style` 默认 `chat_completions`；需要 OpenAI Responses 协议时设 `responses`；Anthropic 协议由 `provider=anthropic` 决定，走 `/messages`。
- 兼容任意 OpenAI Chat Completions 兼容网关（包括自建中转）：`base_url` 形如 `http://host:port/v1` 时会自动拼接 `/chat/completions`。
- 流式请求会带 `stream_options.include_usage=true` 以获取 token 用量；**只有 base_url 含 `dashscope` 时不发**（部分 DashScope 部署会拒绝）。
- 推理内容兼容 `reasoning_content`（OpenAI 兼容）与 `reasoning`（部分网关）字段，界面会单独展示。
- **Linux 容器里没有系统密钥链**，`model_settings.update` 不接受明文 `api_key`（会报 `Persistent model API keys require macOS Keychain or Windows DPAPI; use an environment variable`），请用环境变量 `OVI_AGENT_<PROVIDER>_API_KEY`（如 `OVI_AGENT_QWEN_API_KEY`）。
- 主模型之外支持 4 个后台角色：`reflection`（运行后反思）、`maintenance`（记忆维护）、`summary`（上下文摘要）、`skill_learning`（技能学习）；默认 `inherit_main=true` 跟随主模型，也可单独指定 provider / model 或关闭。

### 5.4 环境变量全表

| 变量 | 默认值 | 说明 |
|---|---|---|
| `OVI_AGENT_HOST` | `127.0.0.1` | 监听地址（容器里设 `0.0.0.0`） |
| `OVI_AGENT_PORT` | `8765` | 监听端口（桌面端默认连 8765） |
| `OVI_AGENT_PROVIDER` | `openai` | 模型提供商：openai / qwen / deepseek / anthropic |
| `OVI_AGENT_MODEL` | `gpt-4.1-mini` | 模型名 |
| `OVI_AGENT_API_KEY` | 空 | 通用 API Key（也可用 `OVI_AGENT_<PROVIDER>_API_KEY`） |
| `OVI_AGENT_BASE_URL` | `https://api.openai.com/v1` | OpenAI 兼容网关地址 |
| `OVI_AGENT_MEMORY_EMBEDDING_MODEL` | 空 | 记忆向量模型（不填则只用 FTS5） |
| `OVI_AGENT_MEMORY_EMBEDDING_BASE_URL` | `https://api.openai.com/v1` | 向量服务地址 |
| `OVI_AGENT_MEMORY_EMBEDDING_API_KEY` | 空 | 向量服务 Key |
| `OVI_AGENT_SEARCH_PROVIDER` | `auto` | 搜索提供方（auto / duckduckgo / tavily） |
| `OVI_AGENT_TAVILY_API_KEY` | 空 | Tavily 搜索 Key |
| `OVI_AGENT_HTTP_ALLOW_PRIVATE_NETWORK` | `false` | 是否允许 `http_request` 访问内网（默认拒绝） |
| `OVI_AGENT_DATA_DIR` | `backend-java/.ovi-agent-java` | 数据目录（DB、记忆、产物、技能、密钥） |
| `OVI_AGENT_WORKSPACE_DIR` | `backend-java/workspace` | 工作区（Agent 唯一可读写范围） |
| `OVI_AGENT_USER_SKILLS_DIR` | `~/.ovi-agent/skills` | 用户级 Skill 目录 |
| `OVI_AGENT_WEB_DIR` | 空 | 内置前端静态目录（Docker 镜像设为 `/app/web`） |
| `OVI_AGENT_ALLOWED_ORIGINS` | `http://localhost:8765,http://127.0.0.1:8765` | 启用 web_dir 时 `/rpc` 的 Origin 白名单；HTTP Host 白名单也由此推导（对外访问时加入实际地址） |
| `OVI_AGENT_COMPUTER_ENABLED` | `false` | 是否启用电脑操作（需要 Swift helper） |
| `OVI_AGENT_BENCHMARK_CONTAINER` | `false` | 基准容器模式（锁定工具集、放宽沙箱） |
| `OVI_AGENT_MAX_STEPS` | `12` | 单次 Run 最大步数 |
| `OVI_AGENT_RUN_WARNING_TOKENS` | `80000` | 预算预警阈值（token） |
| `OVI_AGENT_RUN_FINALIZATION_TOKENS` | `100000` | 强制收尾阈值（token） |
| `OVI_AGENT_RUN_HARD_TOKENS` | `120000` | 硬停阈值（token） |
| `OVI_AGENT_RUN_WARNING_MODEL_CALLS` | `16` | 预算预警阈值（模型调用次数） |
| `OVI_AGENT_RUN_FINALIZATION_MODEL_CALLS` | `20` | 强制收尾阈值（模型调用次数） |
| `OVI_AGENT_RUN_HARD_MODEL_CALLS` | `24` | 硬停阈值（模型调用次数） |

### 5.5 数据目录与文件布局

启动时会自动创建这些目录（都在 `OVI_AGENT_DATA_DIR` 下）：

```
backend-java/.ovi-agent-java/
├── ovi-agent-java.db        SQLite 数据库（21 张表）
├── artifacts/               交付物文件
├── memory/                  长期记忆 Markdown（*.md）与 CORE.md
├── skills/                  项目级 Skill
├── screenshots/             电脑操作截图
└── settings/                secrets.json 等设置
```

工作区 `backend-java/workspace/` 是 Agent 唯一能读写的目录，所有路径都会经过 `Sandbox.resolve` 校验，无法越出工作区。

## 六、系统架构

### 6.1 六层结构与数据表

系统按职责分层：

- **入口层**：`OviAgentApplication`（Spring Boot）+ `server/WebSocketConfig`（`/rpc`）+ `server/HttpController`（`/health`、artifact、截图）+ `server/Hub`（JSON-RPC 分发与广播）。
- **编排层**：`application/Application`（70 个 RPC handler、`executeRun`、审批、自动化、postRun、Skill/MCP/Extension 管理）。
- **核心服务层**：`core/`（`RuntimePolicy`、`ContextManager`、`Sandbox`、`PermissionRules`、`SecretStore`、`CheckpointStore`、`EvidenceStore`、`MemoryService`、`MemorySearch`、`MemoryMarkdownStore`、`WikiService`、`TaskService`、`ComputerGuard`、`RunInsights`）。
- **Agent 层**：`agent/`（`ModelClient`、`ToolExecutor`、`AgentTools`、`McpManager`、`ComputerClient`）。
- **自进化层**：`skill/`（`SkillLearningService`、`SkillTrials`、`SkillRuntime`、`SkillDataset`、`SkillAnalysis`、`SkillRSI`、`SkillRecordServer`）。
- **存储与外部**：SQLite（21 张表）+ `memory/*.md`、`CORE.md` + `mcp.json` + artifacts/screenshots + MCP 子进程 + Swift helper + Docker 容器。

**数据模型**：SQLite 存储的表

![数据模型：SQLite 的 21 张表](diagrams/beginner-tables.svg)

*图：数据模型：会话与执行、记忆与知识、治理与安全、Skill 自进化四组表*

> **面试中怎么讲**：分层是按“谁有决定权”划的：Hub 只管收发，Application 负责编排和 70 个 RPC，agent 和 core 负责执行与预算，PermissionRules、Sandbox、CheckpointStore 这些治理模块横在所有工具调用前面。模型只提议，执行权全在 Host 这边，安全和恢复逻辑才有地方落。

### 6.2 70 个 RPC 方法地图

前端与 Host 之间只通过这 70 个方法通信，按功能分组如下：

![RPC 地图：70 个 JSON-RPC 方法按功能分组](diagrams/beginner-rpc.svg)

*图：RPC 地图：12 组共 70 个方法（系统与模型 5、会话 7、运行 6、自动化 6、审批 4、交付物 2、记忆 6、Wiki 6、任务与候选 7、电脑 3、扩展 6、Skill 与 RSI 12）*

调用方式：

```json
→ {"jsonrpc":"2.0","id":1,"method":"conversation.send","params":{"conversation_id":"c1","content":"你好"}}
← {"jsonrpc":"2.0","id":1,"result":{"conversation_id":"c1","content":"你好！","run":{...},"result":{...}}}
```

服务端还会主动推「通知」（没有 `id`）：`agent.event`（执行事件）、`approval.required`、`approval.resolved`、`artifact.created`。

---

> **面试中怎么讲**：前后端只有一条 WebSocket，上面跑 JSON-RPC 2.0：带 id 的是请求，服务端推的不带 id 当通知。选它是因为流式 token 和执行事件本来就要服务端主动推，用 REST 得再开 SSE 或轮询；一条连接加自带错误码，前端按 code 分支就行，70 个方法还能在 system.info 里直接列出来做契约测试。

## 七、Agent Runtime 与 Agent Loop

> 本章说明一条消息进入后循环如何推进、每一轮执行哪些步骤，以及循环在什么条件下终止。

### 1. Run 的创建流程

流程：用户在输入框提交 → 前端发 `conversation.send` → Host 依次写入用户消息、创建 Run 记录、把 `executeRun` 提交到线程池。后续步骤在后台任务中执行，前端通过 `agent.event` 事件实时获取进度。

代码路径：

```
conversation.send
  └─ addMessage(conversationId, {role:"user", content})
  └─ newRun(conversationId, content, mode)        // 写 runs 表，status=pending
  └─ executeRunAsync(runId)                       // 提交线程池
       └─ executeRun(run)                         // 核心循环，见下
```

首轮上下文由 `ContextManager.prepare` 构造，system 消息由这些片段拼成：

```
baseSystem
+ Core memory（核心记忆）
+ Long-term memory index（长期记忆索引）
+ Wiki index（已审核 Wiki 索引）
+ Active task state（活动任务）
+ Available skills（Skill 目录）
+ Rolling conversation summary（滚动摘要，如有）
```

历史消息经 `reduceMessage` 截断长工具结果后，按顺序拼在 system 之后。

### 2. 主循环

`executeRun` 的主循环为 `for (steps = startStep; steps <= maxSteps; steps++)`，每轮按固定顺序执行：

```
① 预算检查        runBudget.evaluate(total, modelCalls)
② 上下文准备      contextManager.prepareStep(...)   ← 四道压缩闸门在这里
③ 保存检查点      checkpoints.save(... next_step=steps)
④ 模型调用        model.complete(...)                ← 流式 delta 广播
⑤ 写入 assistant 消息 + 累加 usage
⑥ 判断是否包含工具调用：
     ├─ 没有 → 结束循环，Run completed
     └─ 有   → 逐个执行工具 → 写 tool 消息/事件/证据 → 检查点 next_step=steps+1 → 下一轮
```

**这样排序的原因**：

- **预算检查在最前**：避免已经超支仍继续发请求。
- **上下文准备在检查点之前**：检查点保存的正是本次要发给模型的内容。
- **检查点在模型调用之前**：请求中途失败时可从这个输入边界恢复。
- **工具执行后更新检查点**：恢复时已执行的工具调用不会重跑。

**对应代码（`executeRun` 主循环主干，原文节选，`...` 表示省略）**：

```java
// Application.java · executeRun
// 每轮固定按“预算检查 → 上下文准备 → 模型调用 → 工具执行 → 检查点”推进。
for (steps = startStep; steps <= settings.getMaxSteps(); steps++) {
    // ① 预算检查：超限立刻停止；warning 发事件；finalizing 进入无工具收尾
    RuntimePolicy.BudgetDecision budgetDecision = runBudget.evaluate(total, modelCalls);
    if (budgetDecision.exceeded()) {
        throw new RuntimePolicy.RuntimePolicyError("Run budget exceeded by " + budgetDecision.reason, "run_budget");
    }
    boolean forceFinal = budgetDecision.shouldFinalize();
    List<List<Map<String, Object>>> toolDefs = tools.toolDefinitions(mode);
    List<Map<String, Object>> baseTools = new ArrayList<>(toolDefs.get(0));
    List<Map<String, Object>> extraTools = new ArrayList<>(toolDefs.get(1));
    if (forceFinal) {                       // 收尾轮：收回工具声明 + 追加“不要调工具”的系统指令
        baseTools = new ArrayList<>();
        extraTools = new ArrayList<>();
    }
    Map<String, Object> finalInstruction = mapOf("role", "system", "content",
            "The run budget is closing. Return the best truthful final answer now. Do not call tools. ...");
    ContextManager.ContextDecision stepContext = contextManager.prepareStep(modelMessages, provider, modelName,
            toolSchemaTokens + (forceFinal ? estimator.countMessage(finalInstruction) : 0),
            (source, previous) -> summarizeContext(source, previous, run));
    ...
    // ② 模型请求前存检查点（next_step=steps）：中断后可从这个输入边界重放
    Map<String, Object> checkpointState = new LinkedHashMap<>();
    checkpointState.put("model_messages", modelMessages);
    checkpointState.put("usage", total);
    checkpointState.put("next_step", steps);
    checkpointState.put("plan_task_id", planTaskId);
    checkpointState.put("activated_tools", activated);
    checkpointState.put("model_calls", modelCalls);
    checkpoints.save(runId, conversationId, steps, checkpointState);
    // ③ 模型调用 + 累加 usage + 调用后再检查一次预算
    ModelClient.ModelReply reply = model.complete(requestMessages, extraTools, baseTools, onTextDelta, onReasoningDelta);
    modelCalls += 1;
    for (String key : new ArrayList<>(total.keySet())) {
        total.put(key, RuntimePolicy.intVal(total.get(key)) + RuntimePolicy.intVal(reply.usage.get(key)));
    }
    ...
    if (reply.toolCalls.isEmpty()) {
        finalContent = reply.content == null ? "" : reply.content;
        completedLoop = true;
        break;
    }
    // ④ 逐个执行工具（同一轮不并行）：写 tool 消息、事件、证据
    for (Map<String, Object> call : reply.toolCalls) {
        output = tools.execute(runId, str(call.get("name")), Json.toMap(call.get("arguments")),
                str(call.get("id")), mode);
        Map<String, Object> toolMessage = new LinkedHashMap<>();
        toolMessage.put("role", "tool");
        toolMessage.put("content", (output == null || output.isEmpty())
                ? (error == null ? "" : error) : output);     // 空输出必须 ""，不能 null
        ...
    }
    // ⑤ 工具后的检查点（next_step=steps+1）：已执行完的工具不会在恢复时重跑
    nextState.put("next_step", steps + 1);
    checkpoints.save(runId, conversationId, steps, nextState);
}
```

**一次实测的 trace 示例**（简化）

```
step=1  model_request    request_sha256=7522...   (工具声明 11 个，历史 1 条)
        assistant_message  tool_calls=[list_files {"path":"."}]
        tool_call          list_files
        tool_result        success=true output="notes.txt\nsrc/"
step=2  model_request    request_sha256=14c5...   (多了 tool 结果)
        assistant_message  content="当前工作区包含一个 notes.txt 文件和一个 src/ 目录。"
        agent_completed    stop_reason=completed
```

> **面试中怎么讲**：主循环的顺序是刻意排的：先查预算再准备上下文，避免已经超支还发请求；上下文准备好才存检查点，因为检查点存的就是这一步要发给模型的东西；检查点在模型调用之前，请求中途断了能从这个输入边界恢复；工具执行完再存一次，恢复时已执行的工具不会重跑。

### 3. 模型工具调用

**模型返回的 `tool_calls` 只是提议，Host 按顺序逐个执行**（同一轮多个调用不并行，以保证顺序一致）。每个调用产生：

- `tool_call` 事件（模型请求的调用）
- `tool_result` 事件（执行结果）
- `evidence` 证据（原文 + `content_sha256`）
- 一条 `role=tool` 消息（带 `tool_call_id`，供下一轮模型匹配）

`ModelClient` 支持三种协议，最终都归一成 `ModelReply(content, reasoning, tool_calls, usage)`：

- **OpenAI Chat Completions**：`/chat/completions`，流式时 `stream: true` + `stream_options.include_usage`（仅 base_url 含 dashscope 时省略），解析 `delta.content / reasoning_content / tool_calls`。
- **OpenAI Responses**：`/responses`，工具定义扁平化，解析 `response.output_text.delta`、`response.reasoning_summary_text.delta`、`response.output_item.added`、`response.function_call_arguments.delta`、`response.completed`。
- **Anthropic Messages**：`/messages`，把 system 抽成顶层字段、tool 结果转 `tool_result` 块、assistant tool_calls 转 `tool_use` 块；流式解析 `message_start / content_block_start / content_block_delta / message_delta`。

usage 归一化（含 OpenAI `cached_tokens`、`prompt_cache_hit_tokens`、Anthropic `cache_read` / `cache_creation`，输入总量把缓存 token 计入）。

OpenAI Chat 流式请求（`agent/ModelClient.java` 的 `streamChat`）有两个细节：`stream_options.include_usage` 只在 base_url 含 `dashscope` 时省略，其余网关必须携带，否则流式响应的 usage 全为 0；usage 位于末尾不带 choices 的 chunk 中。

```java
// agent/ModelClient.java · streamChat
Map<String, Object> requestBody = new LinkedHashMap<>(body);
requestBody.put("stream", true);
// 仅 DashScope 网关会拒绝 stream_options；其它 OpenAI 兼容网关保留以获取流式 usage。
if (!baseUrl.toLowerCase(Locale.ROOT).contains("dashscope")) {
    Map<String, Object> streamOptions = new LinkedHashMap<>();
    streamOptions.put("include_usage", true);
    requestBody.put("stream_options", streamOptions);
}
...
String line;
while ((line = reader.readLine()) != null) {
    if (!line.startsWith("data:")) continue;          // SSE：逐行读 "data: {...}"
    String raw = line.substring(5).strip();
    if ("[DONE]".equals(raw)) break;
    JsonNode chunk = Json.MAPPER.readTree(raw);
    if (chunk.has("usage") && !chunk.get("usage").isNull() && chunk.get("usage").size() > 0) {
        usage = chunk.get("usage");                   // 末尾的 usage chunk 没有 choices
    }
    JsonNode choices = chunk.path("choices");
    if (!choices.isArray() || choices.isEmpty()) continue;
    JsonNode content = choices.get(0).path("delta").get("content");
    if (content != null && !content.isNull() && !content.asText().isEmpty()) {
        textParts.add(content.asText());
        if (onTextDelta != null) onTextDelta.accept(content.asText());
    }
}
```

### 4. 长任务逐轮整理上下文

见第九节。每步 `prepareStep` 先截断长工具结果，再超预算时摘要旧前缀并保留近期消息，最后才按用户轮次丢弃最早消息；任何阶段超 `max_input` 抛错。

### 5. 循环约束

| 约束 | 触发条件 | 结果 |
|---|---|---|
| 步数上限 | `steps > max_steps`（默认 12） | `stop_reason=max_steps` |
| 三级预算（token） | 80k 预警 / 100k 收尾 / 120k 硬停 | 发事件 / 强制无工具收尾 / `run_budget` 失败 |
| 三级预算（模型调用） | 16 / 20 / 24 次 | 同上 |
| 重复调用守卫 | 连续 3 轮相同工具调用签名 | `repeated_tool_call` 失败 |
| 电脑停滞守卫 | 连续失败或画面指纹不变 3 次 | `computer_stagnation` 失败 |
| 上下文上限 | 最终估算超 `max_input` | 抛 `IllegalArgumentException` |

三级预算与重复调用守卫实现在 `core/RuntimePolicy.java` 中，代码较短：

```java
// core/RuntimePolicy.java · RunBudgetConfig / RunBudget.evaluate
public static class RunBudgetConfig {
    public int warningTokens = 80_000;
    public int finalizationTokens = 100_000;
    public int hardTokens = 120_000;
    public int warningModelCalls = 16;
    public int finalizationModelCalls = 20;
    public int hardModelCalls = 24;

    public RunBudgetConfig(int warningTokens, int finalizationTokens, int hardTokens,
                           int warningModelCalls, int finalizationModelCalls, int hardModelCalls) {
        if (!(0 < warningTokens && warningTokens < finalizationTokens && finalizationTokens < hardTokens)) {
            throw new IllegalArgumentException("token budget thresholds must increase");
        }
        ...      // 模型调用阈值同样校验严格递增
    }
}

public BudgetDecision evaluate(Map<String, Object> usage, int modelCalls) {
    int tokens = intVal(usage == null ? null : usage.get("input_tokens"))
            + intVal(usage == null ? null : usage.get("output_tokens"));
    if (tokens >= config.hardTokens || modelCalls >= config.hardModelCalls) {
        String reason = tokens >= config.hardTokens ? "tokens" : "model_calls";
        return new BudgetDecision("exceeded", reason, tokens, modelCalls);       // → 抛错终止
    }
    if (tokens >= config.finalizationTokens || modelCalls >= config.finalizationModelCalls) {
        return new BudgetDecision("finalizing", reason, tokens, modelCalls);     // → 无工具收尾轮
    }
    if (tokens >= config.warningTokens || modelCalls >= config.warningModelCalls) {
        return new BudgetDecision("warning", reason, tokens, modelCalls);        // → 只发事件
    }
    return new BudgetDecision("normal", null, tokens, modelCalls);
}

// core/RuntimePolicy.java · RepeatedToolCallGuard.observe
public void observe(List<Map<String, Object>> calls) {
    List<Map<String, Object>> normalized = new ArrayList<>();
    for (Map<String, Object> call : calls) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", call.get("name") == null ? "" : String.valueOf(call.get("name")));
        Object args = call.get("arguments");
        item.put("arguments", args instanceof Map ? args : new LinkedHashMap<>());
        normalized.add(item);
    }
    String encoded = Json.dumps(sortKeysDeep(normalized));
    String signature = sha256Hex(encoded);            // 参数键序无关的调用签名
    if (signature.equals(lastSignature)) count += 1;
    else { lastSignature = signature; count = 1; }
    if (count >= limit) {                             // 默认 3 轮相同调用
        throw new RuntimePolicyError("Repeated tool call loop detected: " + joined, "repeated_tool_call");
    }
}
```

> **面试中怎么讲**：防失控不是只靠 max_steps。我做了 token 和模型调用次数两套三级阈值：预警只记事件，收尾轮收回工具声明强制模型给结论，硬上限直接停；另外还有连续 3 轮相同调用的重复守卫和电脑操作的停滞守卫。设计上宁可提前强制收尾，也不让它无限烧 token。

### 6. 中断恢复

见 4.3。检查点保存于每个模型请求前与每轮工具执行后；`run.recover` 克隆检查点并继承 `usage`、`model_calls`、`activated_tools`。

### 7. 可观测性：事件、Trace 与证据

- `events` 表：`agent_started / context_prepared / model_request / assistant_message / tool_call / tool_result / approval_requested / approval_resolved / agent_completed / agent_failed / run_recovered / auxiliary_model_completed / post_run_started / post_run_completed` 等，带 `sequence`。
- `trace.get`：按 sequence 返回事件（默认隐藏 `model_request.request`，`include_model_requests=true` 才返回完整请求），并用 `RunInsights.summarizeRunUsage` 汇总主模型 / 各辅助角色 / provider 总用量 / 预算状态（继承用量不重复计费）。
- `evidence` 表：工具结果原文 + `content_sha256`，支持 `evidence_search` 过滤后再截断 limit。

![可观测性：事件流、Trace 与证据](diagrams/observability.svg)

*图：可观测性：事件按 Run 持久化，Trace 汇总用量与预算，证据保存原文与哈希*

> **面试中怎么讲**：可观测性我拆成三层存：events 是持久事实、可以回放；trace 是给人看的汇总，带用量和预算轨迹；evidence 存工具结果原文和 sha256，用来核对结论依据。模型原始请求也落库，但默认不随事件返回，避免界面被大 payload 拖慢。

## 八、Agent Harness 设计

### 1. 一条用户消息的处理流程

`conversation.send` → `addMessage`（首条用户消息自动生成会话标题，并广播 `conversation.updated`）→ `newRun` → `executeRun` → 返回 `{conversation_id, content, run, result, plan_task_id}`。

**调用语义**：`conversation.send` 会阻塞到 Run 结束（可能持续数分钟）才返回，期间前端依靠事件流获取进度。因此前端为该调用设置了 30 分钟超时，普通 RPC 则为 30 秒。

![首次对话：一条消息的完整旅程](diagrams/beginner-flow.svg)

*图：首次对话：前端视角 5 步、Host 视角 4 步、返回字段含义、模型调用三种协议*


### 2. 循环结构

见 4.1 / 7.2。每轮按「预算检查 → 上下文准备 → 模型调用 → 工具执行 → 检查点」固定顺序执行，检查点同时保存「请求前」与「工具后」两个边界。

### 3. 模型调用单独封装

`agent/ModelClient` 只负责协议适配与流式解析；`agent/ModelInvoker` 接口让 RSI 试跑 `Session` 可以替换模型边界而不改主循环；`ToolExecutor.Services` 与 `SkillHost` 接口把 Application 的能力显式注入给工具执行器与自进化模块，便于测试替身与后续拆分——全部依赖通过构造器显式传入，没有静态全局状态。

![模型客户端：三种协议、角色模型与流式用量](diagrams/model-client.svg)

*图：模型客户端：三种协议、角色模型配置与流式解析及用量记录*

> **面试中怎么讲**：模型客户端我没用 SDK，自己实现了 OpenAI Chat、Responses 和 Anthropic 三种协议。原因是要处理网关差异：有的网关必须带 stream_options 才给流式 usage，有的会拒绝；空工具输出必须是空字符串，发 null 会被某些网关 400。这些只有自己掌控请求体才能处理，用量归一化也要靠它才能把缓存 token 算对。

### 4. 工具执行的准入检查

执行前按顺序检查：

```
benchmark 容器锁定工具集 → plan 模式白名单 → tool_catalog 激活 → 可见性
→ computer/mcp 审批 → 文件/命令/网络工具各自的审批与沙箱
→ 服务工具（记忆/Wiki/Task/Evidence/Automation）的持久化操作审批
```

未激活工具会得到 `Tool X is not active; call tool_catalog first`；未通过审批返回 `Denied by user`。

**对应代码（`agent/ToolExecutor.java` 的 `execute` 门禁顺序）**：先检查 benchmark / plan 白名单，再确认工具是否可见（已激活），最后进入审批与执行：

```java
// agent/ToolExecutor.java · execute 与 activateTools
public String execute(String runId, String name, Map<String, Object> arguments, String callId, String mode) {
    // Plan 模式限制副作用；普通模式也必须先通过工具激活与审批门禁。
    if (settings.isBenchmarkContainer() && !AgentTools.BENCHMARK_TOOLS.contains(name)) {
        throw new SecurityException("Tool " + name + " is disabled during benchmark execution; ...");
    }
    if ("plan".equals(mode) && !AgentTools.PLAN_ALLOWED_TOOLS.contains(name) && !name.startsWith("computer_observe")) {
        throw new SecurityException("Tool " + name + " is not available in plan mode");
    }
    if ("tool_catalog".equals(name)) return Json.dumps(activateTools(str(arguments.get("query")), mode));
    Set<String> visible = new java.util.HashSet<>();
    for (List<Map<String, Object>> group : toolDefinitions(mode)) {
        for (Map<String, Object> definition : group) visible.add(AgentTools.functionName(definition));
    }
    if (!visible.contains(name)) {
        throw new SecurityException("Tool " + name + " is not active; call tool_catalog first");
    }
    if (name.startsWith("mcp__")) {
        String permission = mcp.permission(name);                 // human_approval / allowed / forbidden
        if ("forbidden".equals(permission)) throw new SecurityException("MCP tool is forbidden by policy");
        if ("human_approval".equals(permission)) {
            Map<String, Object> args = new LinkedHashMap<>(arguments);
            args.put("tool_name", name);
            if (!approve.approve(runId, callId, args, "调用 MCP 工具 " + name)) return "Denied by user";
        }
        ...
    }
    switch (name) {
        case "read_file" -> {
            Path path = sandbox.resolve(str(arguments.get("path")), true);   // 路径沙箱
            return Files.readString(path, StandardCharsets.UTF_8);
        }
        case "write_file" -> {
            requireApproval(runId, callId, name, arguments, "写入工作区文件");
            Path path = sandbox.resolve(str(arguments.get("path")));
            Files.writeString(path, content, StandardCharsets.UTF_8);
            return "Wrote " + content.getBytes(StandardCharsets.UTF_8).length + " bytes to " + path.getFileName();
        }
        case "shell" -> {
            requireApproval(runId, callId, name, arguments, "执行本地命令");
            List<String> argv = new ArrayList<>();
            argv.addAll(splitCommand(command));        // 不经 shell 解释（benchmark 容器除外）
            Sandbox.ProcessResult result = sandbox.run(argv.get(0), argv.subList(1, argv.size()), null, null,
                    timeout, "workspace", "allowed");
            return "exit_code=" + result.returncode + "\n" + output;
        }
        ...
    }
}
```

**为什么按需激活工具**：工具声明本身占用上下文（每份声明几十到几百 token），工具越多模型也越容易选错。因此核心工具常驻，其余工具通过 `tool_catalog` 检索后激活：

```java
// agent/ToolExecutor.java · activateTools
List<Map<String, Object>> options = new ArrayList<>(AgentTools.builtinToolDefinitions(mode));
if (!"plan".equals(mode)) {
    options.addAll(mcp.toolDefinitions());
    options.addAll(computer.toolDefinitions());
}
List<Map<String, Object>> matches = new ArrayList<>();
for (Map<String, Object> definition : options) {
    String name = AgentTools.functionName(definition);
    String searchable = (name + " " + (desc == null ? "" : desc)).toLowerCase(Locale.ROOT);
    boolean matched = terms.isEmpty();
    for (String term : terms) if (searchable.contains(term)) { matched = true; break; }
    if (!"tool_catalog".equals(name) && matched) matches.add(definition);
}
List<Map<String, Object>> limited = matches.subList(0, Math.min(8, matches.size()));
for (Map<String, Object> d : limited) {
    String name = AgentTools.functionName(d);
    chosen.add(name);
    activatedTools.add(name);                 // 下一个模型步骤可见
}
```

![工具激活：tool_catalog 与按需可见工具](diagrams/tool-catalog.svg)

*图：工具激活：tool_catalog 激活流程、模型可见工具与边界约束*

> **面试中怎么讲**：工具编排我没用向量检索去路由，而是分层：11 个核心工具常驻，其余 27 个通过 tool_catalog 按能力检索激活，一次最多 8 个。理由很直接：工具声明本身占上下文，全量暴露几十个既挤预算又容易选错；而且执行前还有 plan 白名单、激活可见性、审批、沙箱几道门，激活了也不等于能执行。工具集合固定、描述短，关键词匹配就够，不需要 RAG 那套语义索引。

### 5. 计划模式

Plan 模式下只暴露 `PLAN_ALLOWED_TOOLS` 白名单工具（读文件、列目录、搜索、时间、历史/会话搜索、记忆/ Wiki 读、任务、证据、tool_catalog、`computer_observe`）；系统提示要求只做调研、不产生副作用，并创建一个 pending Task。`ToolExecutor.execute` 对白名单外的工具同样会拒绝。

### 6. 审批

- **触发**：`write_file`、`shell`、`http_request` 的非 GET/HEAD、`publish_file` 不审批、`computer_*`（除 observe）、需人审的 MCP、持久化工具（memory_create/update/archive、core_memory_*、automation_create/pause/resume/cancel）。
- **规则**：`permission_rules` 按工具名 + 完整参数 HMAC 匹配；作用域优先级 run > conversation > global，作用域内取最新；无规则则待审批。
- **持久规则需要 OS 保护签名密钥**（macOS Keychain / Windows DPAPI），否则只允许 `once`。
- **审批异步等待**：`approvalWaiters` 以 `CompletableFuture` 挂起，前端选择允许/拒绝（及作用域），`resolveApproval` 写规则、唤醒 Run；等待期间 Host 广播 `approval.required/resolved`，桌面端可弹出独立置顶审批窗口。

**对应代码（三步：规则判定 → 等待用户决定 → 写回规则并唤醒 Run）**：

```java
// Application.java · requestApproval（工具执行前调用，阻塞直到用户决定）
// 1) 先查 permission_rules：allow 直接放行，deny 直接拒绝，没有命中才进入待审批
PermissionRules.PermissionVerdict verdict = permissionRules.evaluate(toolName, conversationId, runId, arguments);
if ("allow".equals(verdict.effect)) return true;
if ("deny".equals(verdict.effect)) return false;
// 2) 落库 + 注册 future + 广播给桌面端（无签名密钥时只允许 once 作用域）
approval.put("available_scopes", permissionRules.signingKey() != null
        ? List.of("once", "run", "conversation", "global") : List.of("once"));
db.execute("INSERT INTO approvals VALUES(?,?,?,?)", aid, Json.dumps(approval), "pending", stamp);
CompletableFuture<Boolean> future = new CompletableFuture<>();
approvalWaiters.put(aid, future);
broadcast("approval.required", approval);
try {
    return future.get();          // ← Run 所在线程在这里阻塞，等 approval.approve / approval.deny 唤醒
} finally {
    approvalWaiters.remove(aid);
}

// Application.java · resolveApproval（approval.approve / approval.deny 的共同实现）
if (!"pending".equals(approval.get("status"))) throw new RpcFault(-32001, "Approval is already resolved");
if (!"once".equals(scope) && permissionRules.signingKey() == null) {
    throw new RpcFault(-32001, "Persistent approval rules require an OS-protected signing key");
}
Map<String, Object> rule = null;
if (!"once".equals(scope)) {
    // Persistent decisions are bound to the exact tool arguments and the
    // chosen scope; an edited command must be approved separately.
    String scopeId = "run".equals(scope) ? str(approval.get("run_id"))
            : "conversation".equals(scope) ? str(approval.get("conversation_id")) : "*";
    rule = permissionRules.add(str(approval.getOrDefault("tool_name", "tool")), decision ? "allow" : "deny",
            scope, scopeId, Json.toMap(approval.get("arguments")), ...);
}
...
CompletableFuture<Boolean> waiter = approvalWaiters.get(aid);
if (waiter != null && !waiter.isDone()) waiter.complete(decision);   // ← 唤醒挂起的 Run
broadcast("approval.resolved", approval);
```

**HMAC 参数绑定（`core/PermissionRules.java`）**：规则库里不存明文参数，只存「规范化 JSON 的 HMAC」，匹配用常量时间比较；同时按作用域优先级 `run > conversation > global` 选最新命中规则：

```java
// core/PermissionRules.java · matcherFor / matches / evaluate
public Map<String, Object> matcherFor(Map<String, Object> arguments) {
    if (signingKey == null) throw new IllegalStateException("persistent permission signing key is unavailable");
    // JSON 规范化后，字段顺序不同也能匹配；HMAC 避免持久化明文参数或易猜测的普通哈希。
    String canonical = Json.dumps(sortKeys(arguments == null ? Map.of() : arguments));
    Map<String, Object> matcher = new LinkedHashMap<>();
    matcher.put("version", MATCHER_VERSION);
    matcher.put("arguments_hmac", hmacSha256Hex(canonical));
    return matcher;
}

private boolean matches(Map<String, Object> matcher, Map<String, Object> arguments) {
    if (matcher == null || !(matcher.get("version") instanceof Number n) || n.intValue() != MATCHER_VERSION) return false;
    if (!(matcher.get("arguments_hmac") instanceof String expected) || signingKey == null) return false;
    String actual = String.valueOf(matcherFor(arguments).get("arguments_hmac"));
    return MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8), actual.getBytes(StandardCharsets.UTF_8));
}

public PermissionVerdict evaluate(String toolName, String conversationId, String runId, Map<String, Object> arguments) {
    List<Row> rows = db.fetchAll("SELECT * FROM permission_rules WHERE tool_name=? ORDER BY created_at DESC", toolName);
    List<Row> candidates = new ArrayList<>();
    List<Integer> priorities = new ArrayList<>();
    for (Row row : rows) {
        String scope = row.str("scope", ""), scopeId = row.str("scope_id", "");
        if ("run".equals(scope) && !scopeId.equals(runId)) continue;
        if ("conversation".equals(scope) && !scopeId.equals(conversationId == null ? "" : conversationId)) continue;
        if (!matches(Json.toMap(Json.loads(row.str("matcher_json", "{}"), null)), arguments)) continue;
        int priority = "global".equals(scope) ? 1 : "conversation".equals(scope) ? 2 : 3;
        candidates.add(row);
        priorities.add(priority);
    }
    if (candidates.isEmpty()) return new PermissionVerdict("ask", null);   // 无规则 = 待审批
    // 优先采用范围更窄的规则；同一范围内采用最新规则。
    ...
    return new PermissionVerdict(selected.str("effect", "ask"), selected.str("id"));
}
```

![审批流：触发、判定与生命周期](diagrams/approval-flow.svg)

*图：审批与权限：哪些工具触发审批 → `permission_rules` 判定与异步等待（HMAC 绑定完整参数、作用域优先级）→ 审批生命周期（挂起、广播、写规则、唤醒）*

> **面试中怎么讲**：审批我做了作用域加参数绑定：允许一次、本次运行、当前会话、始终允许，优先级是 run > conversation > global；持久规则存的是规范化参数的 HMAC，不存明文。这样改一个字符就是一次新调用，必须重新审批，不会出现“允许一次 ls 就等于允许所有命令”的漏洞。

### 7. 工作区和子进程

`Sandbox` 三道关：

- **路径**：`resolve` 折叠 `..` 与符号链接后必须仍在 workspace 内，否则 `SandboxError`。
- **环境变量**：只保留白名单（PATH、LANG、HOME 等）+ 显式传入的 env，避免把宿主机凭据带进子进程。
- **隔离**：需要隔离时 macOS 使用 Seatbelt profile（deny default + 最小允许），非 macOS 直接拒绝启动，**绝不放行裸执行**。

> **说明**：在 Linux 容器中执行 `shell` 会得到 `Workspace sandbox is unavailable on this platform; process was not started`。Linux 没有 Seatbelt，系统按设计拒绝执行而不是退化为无沙箱运行，这不是缺陷。

**对应代码（`core/Sandbox.java` 的三道关）**：

```java
// core/Sandbox.java · Sandbox.resolve —— 关 1：路径不能逃出工作区
Path candidate = workspace.resolve(raw == null ? "" : raw).toAbsolutePath().normalize();
if (Files.exists(candidate)) {
    candidate = candidate.toRealPath();              // 折叠符号链接
}
if (!candidate.startsWith(workspace)) {
    throw new SandboxError("Path escapes the workspace");
}
return candidate;

// Sandbox.cleanEnvironment —— 关 2：子进程只继承环境变量白名单
Map<String, String> env = new LinkedHashMap<>();
for (Map.Entry<String, String> e : System.getenv().entrySet()) {
    if (SAFE_ENV.contains(e.getKey().toUpperCase(Locale.ROOT))) env.put(e.getKey(), e.getValue());
}
for (Map.Entry<String, Object> e : additions.entrySet()) {
    String name = String.valueOf(e.getKey());
    if (name.isEmpty() || name.contains("=") || name.indexOf('\0') >= 0) {
        throw new SandboxError("Invalid environment variable name: '" + name + "'");
    }
    env.put(name, ...);                              // 只额外接受显式传入的 env
}

// Sandbox.prepareLaunch —— 关 3：需要隔离时用 Seatbelt，非 macOS 直接拒绝
Path working = (cwd == null ? workspace : cwd.toAbsolutePath().normalize());
if (!working.startsWith(workspace)) throw new SandboxError("Process cwd escapes the workspace");
if (!"host".equals(filesystem) || !"allowed".equals(network)) {
    // 宿主机不支持隔离时直接拒绝，不能悄悄退化为裸执行。
    if (!isDarwin()) {
        throw new SandboxError("Workspace sandbox is unavailable on this platform; process was not started");
    }
    profilePath = seatbeltProfile(filesystem, network);       // deny default + 最小允许
    command = List.of(sandboxExec, "-f", profilePath.toString(), ...);   // 经 /usr/bin/sandbox-exec -f
}
return new ProcessLaunch(command, working, cleanEnvironment(env), profilePath, backend);
```

> **面试中怎么讲**：沙箱的思路是宁可拒绝也不降级：macOS 上用 Seatbelt 给子进程套 profile，路径 resolve 后必须还在工作区里，环境变量只留白名单，shell 用 shlex 拆参数而不是过 shell 解释。Linux 上没有同等内置机制，我选择直接拒绝需要隔离的进程——这是设计决策，不是没做完。

### 8. MCP 和电脑操作

MCP 子进程经过同一套沙箱校验；`McpManager` 维护每进程单一 in-flight 请求（`synchronized` + 序号 + `CompletableFuture`）、读取循环、`notifications/tools/list_changed` 刷新、调用失败时重启但**不重发调用**并明确告知结果不确定。电脑操作用 Swift helper 子进程 + `FileChannel.tryLock` 文件锁租约，`session_mismatch` / `stale_observation` 校验，截图写入 `screenshots/{id}.png`。

### 9. 检查点与恢复

见第十二节。`CheckpointStore` 用 `ON CONFLICT(run_id) DO UPDATE` 覆盖保存，`cloneForRecovery` 复制到新 Run 并写入 `recovered_from_run_id`。

```java
// Application.java · executeRun 中的两处保存点（同一个 state 结构，只差 next_step）
checkpointState.put("model_messages", modelMessages);   // 模型请求前
checkpointState.put("usage", total);
checkpointState.put("next_step", steps);
checkpointState.put("plan_task_id", planTaskId);
checkpointState.put("activated_tools", activated);      // 已激活工具按名排序
checkpointState.put("model_calls", modelCalls);
checkpoints.save(runId, conversationId, steps, checkpointState);
...
nextState.put("model_messages", modelMessages);         // 工具执行后
nextState.put("usage", total);
nextState.put("next_step", steps + 1);
checkpoints.save(runId, conversationId, steps, nextState);

// core/CheckpointStore.java（整表只有一个主键 run_id，覆盖写）
db.execute("INSERT INTO checkpoints(run_id,conversation_id,sequence,data_json,created_at,updated_at) "
        + "VALUES(?,?,?,?,?,?) ON CONFLICT(run_id) DO UPDATE SET "
        + "sequence=excluded.sequence,data_json=excluded.data_json,updated_at=excluded.updated_at", ...);

public Map<String, Object> cloneForRecovery(String sourceRunId, String targetRunId) {
    Map<String, Object> checkpoint = get(sourceRunId);
    if (checkpoint == null) return null;
    Map<String, Object> state = new LinkedHashMap<>(castMap(checkpoint.get("state")));
    state.put("recovered_from_run_id", sourceRunId);    // 新 Run 的审计线索
    return save(targetRunId, ..., state);
}
```

> **面试中怎么讲**：恢复我没做重放，而是克隆检查点起一个新 Run：把当时的 model_messages、累计用量、下一步序号、激活的工具、模型调用次数都继承过来，从下一步继续，已经执行过的工具不会再跑。用量和调用次数也继承，所以恢复后预算不会重复计费。

### 10. 防止运行失控的几道防线

预算三级（含强制无工具收尾）、重复调用守卫、步数上限；自动化认领与恢复另有幂等性保护；桌面操作有停滞守卫。

### 11. 事件、Trace 与证据的用途

事件是持久事实，可回放、审计与统计；Trace 提供可读汇总与预算轨迹；证据保存工具结果原文与哈希，用于核对最终结论的依据并支持 `evidence_search`。持久化的模型请求便于排查问题，且默认不随事件列表返回，避免界面信息过载。

### 12. 定时任务和运行后处理也使用同一套机制

自动化触发的 Run 与普通 Run 共用 `executeRun`、检查点与预算；`postRun` 也在同一应用生命周期中异步执行（记忆反思、维护、Skill 学习、Skill RSI `after_run`），并记录为事件。

![post_run 后处理：记忆反思、维护与 Skill 学习](diagrams/post-run.svg)

*图：post_run 后处理：触发时机、记忆反思与记忆维护、Skill 学习候选提炼、RSI after_run；辅助模型用量单独记录*

## 九、上下文治理与分层记忆

> 本章说明模型上下文窗口有限、历史持续增长时的预算与压缩策略，以及分层记忆的存储、召回与审核机制。

### 1. 上下文和记忆

- **上下文** = 本轮模型可见的输入（system + 历史 + 工具声明）。
- **记忆** = 跨轮持久、经审核后最有选择地进入上下文的事实。
- **关系**：上下文每次请求重新组装，可被压缩；记忆持久存储、按需召回，不可丢失。

### 2. 模型输入

`prepare`（首轮）：`baseSystem` + 核心记忆 + 记忆索引 + Wiki 索引 + 任务上下文 + Skill 目录 + 滚动摘要 + 历史消息。
`prepareStep`（每步）：直接对 `model_messages` 做预算控制，system 消息中的 `Run context summary:` 段作为滚动摘要载体。历史消息转换成模型格式时保留 `tool_calls`、`tool_call_id`、`name`，保证工具配对。

### 3. 输入预算计算

- 上下文窗口：按模型名映射（qwen 131072、claude 200000、gpt-4.1/gpt-5 128000、deepseek 64000，默认 64000）。
- `max_input = max(8192, min(window - 8192, int(window * 0.78)))`，预留输出与误差缓冲。
- `working_input = max(4096, int(max_input * 0.86))`，再扣工具声明 token；工具结果预算为 working 的 25%（下限 2048）。
- Token 估算器：ASCII 字符 /4 + 非 ASCII 字符 + 4；消息额外 +6，工具调用 JSON 也计入。它是快速估算，不替代提供商真实用量。

**示例**：qwen 窗口 131072 → `max_input = min(122880, 102236) = 102236` → `working_input = 87922` → `tool_result_budget = 21980`。这些数值记录在 `context_prepared` 事件中（实测为 `estimated_tokens: 922, max_input_tokens: 102236, working_input_budget: 87922, tool_result_budget_tokens: 21980`）。

### 4. 历史太长压缩

下图给出压缩管线的整体流程：预算阈值的推导、四道闸门的执行顺序，以及必须保持的不变量。

![压缩管线](diagrams/compression-pipeline.svg)

*图：上下文压缩管线：预算推导链、四道闸门、阈值与不变量（`ContextManager` 逐条实现）*

分层策略（四道闸门，按顺序）：

1. **工具结果截断**：单个 tool 结果超过限制只保留首尾，插入 `[tool output compacted: N characters]`。
2. **滚动摘要**：超 working 预算时，保留近期片段（约 working/2），对旧前缀生成摘要（模型总结或回退截取），校验有效性（非空、≤24k、与来源有词项重叠），写入 `kv`，系统消息中 `Run context summary` 更新。摘要本身也受长度限制。
3. **丢弃最早轮次**：缩小后的仍超限时以用户轮次为边界删除最早消息，绝不拆散 assistant tool_call 与对应 tool 消息。
4. **上限校验**：结果超 `max_input` 抛错，防止静默超窗。

每步都重新检查并记录 `context_prepared` 事件（含预算、分项 token、压缩阶段、前后工具结果 token 等）。

![上下文治理与分层压缩](diagrams/context-governance.svg)

*图：上下文治理：系统提示层拼接、历史消息分层压缩、输入预算计算、输出与观测*

#### 阈值速查表

| 项 | 公式 | 说明 |
|---|---|---|
| 上下文窗口 `window` | 按模型名映射 | qwen 131072 · claude 200000 · gpt-4.1/gpt-5 128000 · deepseek 64000 |
| 输入上限 `max_input` | `max(8192, min(window - 8192, int(window * 0.78)))` | 为输出与估算误差留余量 |
| 工作预算 `working_input` | `max(4096, int(max_input * 0.86))` | step 路径再扣 `tool_schema_tokens` |
| 工具结果 `per_tool_chars` | `min(16000, max(1000, int(available * 0.4) * 3))` | 单条 tool 结果上限 |
| 首轮 prepare 口径 | `tool_result_budget = max(2048, working * 0.25)` | 会话首轮组装 |
| 近期保留 `keep` | step：`max(1024, available // 2)`；prepare：`max(4096, working_input // 2)` | 旧前缀做摘要，近期保留 |
| 摘要校验 | 非空 · ≤ 24000 字符 · 与来源共享 ≥2 字符词项 | 不满足 → 回退截取式摘要 |
| Token 估算 | `max(1, ASCII//4 + 非ASCII + 4)`，每条消息 +6 | 仅估算，不替代真实 usage |

#### 六条不变量

1. **原文不改写**：历史消息与 `evidence` 保持原文；每步只构造 `normalized` 视图用于本次模型请求。
2. **配对不拆散**：`suffixStart` 跳过开头的 `role=tool`；`dropFirstRound` 以 `user` 为边界删除，assistant `tool_call` 与对应 tool 结果永远成对。
3. **摘要必须先校验**：非空、≤ 24000 字符、与来源有词项重叠；任一不满足即回退到截取式摘要，不写空摘要。
4. **超上限即报错**：`total > max_input` 抛 `IllegalArgumentException`（`prepare` 与 `prepareStep` 两条路径一致），绝不静默截断。
5. **每步可观测**：`context_prepared` 记录 `compaction_stage`、预算分项、前后工具结果 token、`dropped_messages`。
6. **阶段单调**：`none → tool_results → step_summary`；`prepare` 首轮为 `none → summary_then_history`。

#### 核心实现：`ContextManager.prepareStep`（`core/ContextManager.java`）

四道闸门按顺序落在这一个函数里，原文节选（`...` 表示省略）：

```java
// core/ContextManager.java · ContextManager.prepareStep（每步模型调用前调用）
int window = contextWindow(provider, model);                                    // qwen 131072
int maxInput = Math.max(8_192, Math.min(window - reserveTokens, (int) (window * 0.78)));   // 102236
int workingInput = Math.max(4_096, (int) (maxInput * 0.86));                    // 87922
int available = workingInput - toolSchemaTokens;
if (available <= 0) throw new IllegalArgumentException("tool schemas exceed the working input budget");
int perToolChars = Math.min(toolResultChars, Math.max(1_000, (int) (available * 0.4) * 3));

// 闸门 1：单个 tool 结果超长时只保留首尾，原文仍留在持久化记录里
List<Map<String, Object>> normalized = new ArrayList<>();
normalized.add(messages.get(0));
for (int i = 1; i < messages.size(); i++) normalized.add(reduceMessage(messages.get(i), perToolChars));
String stage = normalized.equals(messages) ? "none" : "tool_results";

// 闸门 2：仍超可用预算 → 保留近期片段，对旧前缀做“模型摘要 + 校验 + 回退”
if (estimator.countMessages(normalized) > available) {
    String marker = "\n\nRun context summary:\n";
    int idx = systemContent.indexOf(marker);
    String baseSystem = idx >= 0 ? systemContent.substring(0, idx) : systemContent;
    List<Map<String, Object>> history = new ArrayList<>(normalized.subList(1, normalized.size()));
    int keepFrom = suffixStart(history, Math.max(1_024, available / 2));        // 近期保留量
    List<Map<String, Object>> older = new ArrayList<>(history.subList(0, keepFrom));
    List<Map<String, Object>> recent = new ArrayList<>(history.subList(keepFrom, history.size()));
    if (older.isEmpty()) throw new IllegalArgumentException("current tool round exceeds the input budget");
    String source = summarySource(older);
    if (source.length() > 24_000) {                                             // 摘要源自身也裁剪
        source = source.substring(0, 12_000) + "\n...[older context clipped]...\n"
                + source.substring(source.length() - 12_000);
    }
    String summary = "";
    if (summarizer != null) {
        try { summary = summarizer.summarize(source, previousSummary).strip(); }
        catch (Exception e) { summary = ""; }
    }
    if (!validSummary(summary, source)) {                                       // 校验：非空、≤24k、有词项重叠
        summary = fallbackSummary(source, previousSummary);                     // 回退：截取式摘要
    }
    int keepSummary = Math.min(12_000, Math.max(1_000, available * 2));        // 摘要也让出空间给工具声明
    if (summary.length() > keepSummary) summary = summary.substring(summary.length() - keepSummary);
    normalized = new ArrayList<>();
    sys.put("content", baseSystem + "\n\nRun context summary:\n" + summary);    // 写回 system 消息
    normalized.add(sys);
    normalized.addAll(recent);
    stage = "step_summary";
}
// 闸门 3 在 prepare（首轮）里：按用户轮次丢最早消息，不拆散 tool_call / tool_result 配对
// 闸门 4：任何阶段最终仍超 max_input 直接报错，绝不静默截断
int total = estimator.countMessages(normalized) + toolSchemaTokens;
if (total > maxInput) {
    throw new IllegalArgumentException("step context exceeds input budget: " + total + " > " + maxInput);
}
```

保证配对不拆散的几个辅助方法（同一文件）：

```java
// core/ContextManager.java · reduceMessage（闸门 1 的截断形态）
if ("tool".equals(item.get("role")) && content instanceof String s && s.length() > limit) {
    String head = s.substring(0, limit / 2);
    String tail = s.substring(s.length() - limit / 2);
    item.put("content", head + "\n\n[tool output compacted: " + s.length() + " characters]\n\n" + tail);
}

// suffixStart：从末尾往前凑近期片段，且开头不能是孤立的 role=tool
while (start < messages.size() && "tool".equals(messages.get(start).get("role"))) {
    start++;
}

// dropFirstRound：删除历史时以 user 为边界，保证 assistant tool_call 与 tool 结果成对
messages.remove(1);
while (messages.size() > 2 && !"user".equals(messages.get(1).get("role"))) {
    messages.remove(1);
}

// validSummary：摘要必须非空、不超过 24000 字符、且与来源共享至少一个词项
if (summary == null || summary.isBlank() || summary.length() > 24_000) return false;
Set<String> sourceTerms = terms(source);
Set<String> summaryTerms = terms(summary);
if (sourceTerms.isEmpty()) return true;
for (String t : sourceTerms) if (summaryTerms.contains(t)) return true;
return false;
```

> **为什么摘要必须先校验**：后台角色模型可能返回空内容、偏离主题或被截断；未经校验的摘要写入 `kv` 后会被后续每轮沿用，错误随之放大。校验失败时退回截取式摘要（`fallbackSummary`），避免写入空摘要。

> **面试中怎么讲**：上下文超预算我用了四道闸门，从代价低到高：先截断长工具结果，保留首尾；还不够就对旧前缀做滚动摘要，摘要必须先校验，空或跑题就退回截取；再不够才按用户轮次丢最早的消息；最后还是超就直接报错，不静默截断。关键是每一步都不拆散工具调用和它的结果，否则模型会读不懂。

### 5. 每步重新检查的必要性

工具结果会累积、单轮就可能超预算；恢复时历史与用量已变化；模型/步骤各自有预算，因此每步请求前和响应后都检查，不能只在开头检查一次。

### 6. 分层记忆

| 层 | 存储位置 | 进入上下文的方式 | 是否需要审核 |
|---|---|---|---|
| 核心记忆 | `CORE.md` + `kv.core_memory_entries` | 每轮直接进 system | 要（候选制） |
| 长期记忆 | `memory/*.md` + `memories` / `memories_fts` / `memory_vectors` | 按请求召回最多 5 条摘要（`recall`），正文 `memory_read` 按需读 | 要 |
| 项目 Wiki | `wiki_entries` | 审核后进索引，正文 `wiki_read` 按需读 | 要 |
| 任务状态 | `tasks` | 活动任务的 Spec 与步骤注入 system | 用户可改 Spec |

![记忆体系与候选审核生命周期](diagrams/memory-system.svg)

*图：记忆体系：四层记忆、检索融合与候选审核生命周期*

![记忆存储：Markdown 持久源与 SQLite 投影](diagrams/memory-storage.svg)

*图：记忆存储：Markdown 持久源、SQLite 投影、写入一致性与重建降级*

> **面试中怎么讲**：记忆分了四层：核心记忆每轮都进 system，是稳定事实；长期记忆按请求召回最多 5 条摘要，正文用 memory_read 按需读；Wiki 是带来源的项目事实；任务状态单独走 Task。为什么不全部塞进去？因为上下文是稀缺资源，按需召回加按需读正文，成本可控，也避免模型被无关内容带偏。所有写入都是候选制，人工五项检查通过才生效。

### 7. 长期记忆

- **存储**：SQLite `memories`（状态 active/candidate/archived/quarantined/superseded）+ `memory/<id>.md`（YAML front matter + 内容）+ `CORE.md`；启动时可从 Markdown 重建 SQLite。原子写（临时文件 + `Files.move`）。
- **检索**：`memories_fts`（trigram FTS5）按 bm25 召回；短查询（2 字符中文）使用 LIKE 回退；配置嵌入模型后增加向量召回，用 RRF（`1/(60+rank)`）融合，过滤后得到最多 5 条已审核摘要。嵌入服务失败降级不阻断 Run。
- **反思**：`postRun` 中 `shouldReflect`（长度 ≥240 或包含持久偏好关键词）触发模型抽取 `memories` 与 `core_updates`，生成候选并去重合并；人工审核后才生效。

**对应代码 1：混合检索与 RRF 融合（`core/MemorySearch.java`）**。FTS5（trigram）按 bm25 召回 + 向量召回，两路排名用 `1/(60+rank)` 相加，最后**只保留已审核（有 `review`）的 active 记忆**：

```java
// core/MemorySearch.java · MemorySearch.recall（每个 Run 最多召回 5 条摘要）
List<String> allTerms = new ArrayList<>();
Matcher m = WORD.matcher(q.toLowerCase(Locale.ROOT));
while (m.find() && allTerms.size() < 32) allTerms.add(m.group());
List<String> terms = new ArrayList<>(), shortTerms = new ArrayList<>();
for (String t : allTerms) {
    if (t.length() >= 3 && terms.size() < 24) terms.add(t);
    else if (t.length() == 2 && shortTerms.size() < 8) shortTerms.add(t);
}
List<String> ftsIds = new ArrayList<>();
if (!terms.isEmpty()) {
    // 每个词加引号，防止用户文本里的 FTS 语法变成 MATCH 表达式
    List<String> quoted = new ArrayList<>();
    for (String t : terms) quoted.add("\"" + t.replace("\"", "\"\"") + "\"");
    String match = String.join(" OR ", quoted);
    List<Row> rows = db.fetchAll(
            "SELECT id FROM memories_fts WHERE memories_fts MATCH ? ORDER BY bm25(memories_fts) LIMIT 30", match);
    for (Row row : rows) ftsIds.add(row.str("id"));
}
for (String term : shortTerms) { ... }          // 2 字符中文走 LIKE 兜底
List<String> vectorIds = new ArrayList<>();
if (embedding != null) {                         // 可选向量召回；失败只降级，不阻断 Run
    try {
        List<Double> queryVector = embedding.embedQuery(q);
        ranked.add(new AbstractMap.SimpleEntry<>(row.str("id"), cosine(queryVector, vec)));
        ranked.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
        for (Map.Entry<String, Double> e : ranked) {
            if (vectorIds.size() >= 30) break;
            if (e.getValue() >= 0.25) vectorIds.add(e.getKey());
        }
    } catch (Exception e) { /* Embedding outages must not interrupt a Run. */ }
}
Map<String, Double> scores = new LinkedHashMap<>();
addRrf(scores, ftsIds, 1.0);                     // RRF 融合
addRrf(scores, vectorIds, 1.0);
...
for (Row row : rows) {
    Map<String, Object> item = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
    Object review = item.get("review");
    boolean reviewed = review instanceof Map<?, ?> rm && !rm.isEmpty();   // 必须有审核记录
    if (reviewed && scores.containsKey(String.valueOf(item.get("id")))) active.add(item);
}
active.sort(...);                                 // 按分数降序，同分按 id
return active.size() > limit ? new ArrayList<>(active.subList(0, limit)) : active;

// addRrf：分数 += weight / (60 + rank)
```

**对应代码 2：候选制与五项人工检查（`core/MemoryService.java`）**。`create` 一律以 `status="candidate"` 落库；只有 `approve` 把五项检查全部置 `true`、且风险扫描（密钥 / 提示注入模式）为零、来源可验证时，才升为 `active`：

```java
// core/MemoryService.java · MemoryService.create（新记忆先当候选）
memory.put("risk_flags", KnowledgeScan.scan(title + "\n" + summary + "\n" + content));
memory.put("status", "candidate");
db.execute("INSERT INTO memories(id,data_json,status,updated_at) VALUES(?,?,?,?)",
        memory.get("id"), Json.dumps(memory), "candidate", stamp);
store.write(memory);              // 同时写 memory/<id>.md（Markdown 是持久源）

// MemoryService.approve —— 人工审核通过的唯一入口（在 BEGIN IMMEDIATE 事务里）
validateReview(reviewer, checks);   // 五项检查：relevance/source/applicability/sensitive_information/prompt_injection
db.immediateTransaction(c -> {
    Row row = Database.queryOne(c, "SELECT data_json FROM memories WHERE id=?", memoryId);
    Map<String, Object> current = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
    if (!"candidate".equals(current.get("status"))) throw new IllegalArgumentException("Only a candidate can be approved");
    current.put("risk_flags", KnowledgeScan.scan(str(current.get("title")) + "\n" + ...));
    if (KnowledgeScan.anyFlag(castFlags(current.get("risk_flags")))) {
        throw new IllegalArgumentException("Candidate contains a secret or instruction pattern; revise it before approval");
    }
    if ("run".equals(current.get("source_type"))
            && Database.queryOne(c, "SELECT 1 FROM runs WHERE id=?", current.get("source_ref")) == null) {
        throw new IllegalArgumentException("Candidate source run cannot be verified");
    }
    current.put("status", "active");
    current.put("review", review);   // {reviewer, checks, reviewed_at}
    Database.update(c, "UPDATE memories SET data_json=?,status=?,updated_at=? WHERE id=?", ...);
    return null;
});
```

**对应代码 3：摘要如何进入系统提示（`core/MemoryService.java`）**。`recall` 只返回线索（id + 标题 + 摘要），正文由模型通过 `memory_read` 按需读取，避免一次注入过多内容：

```java
// core/MemoryService.java · MemoryService.recall
/** One Run receives at most five relevant reviewed cues, never full bodies. */
public String recall(String query) {
    List<Map<String, Object>> memories;
    try {
        memories = search.recall(query, 5);
    } catch (Exception e) {
        return "";
    }
    List<String> lines = new ArrayList<>();
    for (Map<String, Object> memory : memories) {
        String title = clip(str(memory.get("title")).replace("\n", " "), 120);
        String summary = clip(str(memory.get("summary")).replace("\n", " "), 300);
        lines.add("- " + memory.get("id") + ": " + title + " — " + summary);
    }
    return clip(String.join("\n", lines), 2400);
}
```

> **面试中怎么讲**：向量库我最后没上。我算过数据量：active 记忆上限 50 条，候选也就百级，暴力余弦排序 30 个候选就够了；为了这点数据引 Milvus 或 Qdrant，要多一个进程、端口、备份和故障模式，和“零运维”冲突。所以我用的是 SQLite 内嵌 FTS5 加可选 embedding：两路各取前 30，用 RRF 的 1/(60+rank) 融合取前 5；没配 embedding 就只用 FTS5，嵌入服务挂了也降级不阻断 Run。以后数据到万级或多租户，再换 pgvector 或专用向量库。

### 8. 记忆容量维护

active 超过 50 条时触发 `maintain`：按保留分数（访问次数、更新时间、修订次数）选取候选，由维护模型决定 archive/defer（最多归档超出数量的条目），结果写入 `memory_maintenance_state`；归档可恢复；无模型可用时只记录 deferred 状态，不做自动归档。

### 9. 完整示例

用户输入「以后回答都要先给结论」。`postRun` 反思提取「偏好：回答先给结论」候选 → 设置页五项检查通过 → 变为 active；下一次会话 `recall` 命中该摘要线索 → 注入系统提示 → 模型按偏好回答。**未经审核的候选不会影响任何 Run。**

## 十、长期记忆和任务状态

### 10.1 三种持久化层次

1. **上下文内**：此前消息的 `content` 与工具结果（经压缩后）进入上下文。
2. **跨会话持久化**：长期记忆（候选审核制）+ 核心记忆（稳定长期事实）+ Wiki（带来源的项目事实）。
3. **任务状态**：Task 保存目标、约束、步骤、验收条件与关键事实，`task_update` 更新状态/步骤，`activeContext` 注入活动任务（最多 3 个）；Spec 只能由用户 `task.spec_revise` 修订并产生新版本。

### 10.2 记忆写入与维护

写入：`memory_create` 先建候选（带 `risk_flags` 扫描敏感信息与提示注入）；`update` 对 active/quarantined 会新建 supersedes 候选，保留版本链。审核：`memory.approve` 要求 5 项检查全为 true，并验证 source run 存在、风险标记为空；通过后旧记忆变 superseded、新记忆 active，同步 FTS/向量与 Markdown。维护：容量维护 + 每次变更同步索引，启动 `rebuild` 只索引已审核 active 记忆。

### 10.3 任务状态：目标、步骤与版本

![任务状态：Task Spec 版本与绑定](diagrams/task-state.svg)

*图：任务状态：Task 结构、可改字段与计划模式的 pending Task 关系*

Task 结构含 `goal / constraints / success_criteria / steps / key_facts / status / spec_revision / spec_bindings / spec_history / run_ids / revision`。`task.update` 禁止修改 Spec 字段（必须用户 `revise_spec`），更新时合并步骤（按 id 或追加）。Run 开始会绑定当前 Spec 版本，后续 Run 用最新版；`task.plan_accept/reject` 对 pending 计划一次性确认。

> **面试中怎么讲**：任务状态我没让模型随便改：goal、约束、验收条件这些 Spec 字段模型只能读，改必须走用户的 spec_revise，每改一次生成新版本；Run 开始时绑定当前版本，已经跑过的 Run 不受新版本影响。这样任务目标和过程记录可追溯，也防止模型中途把验收标准改松。

### 10.4 避免记忆污染

- 候选制：未经审核不进入上下文；审核强制 5 项检查；风险扫描命中不允许通过，只能修订或隔离。
- 来源校验：来源为 run 时必须能找到 Run 记录；Wiki 文件来源必须位于工作区且存在。
- 去重与相似合并：反思标题+摘要 Jaccard ≥ 0.72 更新而非新建；Skill 候选按工具名 Jaccard ≥ 0.8 合并。
- 嵌入服务告警：仅发送已审核记忆且提示含个人信息时使用本地服务。
- 维护模型只能从候选 ID 中选择归档，不能编造 ID。

## 十一、Agent 范式与计划模式

### 11.1 Agent 范式：模型提议、Host 决策

- 模型输出「消息 + 工具调用」；Host 决定工具是否可见、是否激活、是否审批、是否允许执行，以及结果是否回传。
- 执行结果决定下一步操作；模型不能直接访问文件系统、网络或桌面，均经由 Host 边界。

**设计原因**：模型可能受到提示词注入，可能调用不存在的工具或尝试删除文件。决策权放在 Host 侧，模型无法绕过。

> **面试中怎么讲**：核心是模型提议、Host 决策：模型只输出消息和工具调用，但工具可不可见、要不要审批、能不能执行、结果怎么回传，全是 Host 定的。这么设计是因为模型会被提示词注入，也会调不存在的工具；把决策权放在 Host 侧，模型就没法绕过边界。

### 11.2 普通模式：一次 Run 的执行闭环

用户消息 → 创建 Run → 预算 → 上下文 → 检查点 → 模型 → 工具 → 证据 → 检查点 → … → 完成/失败/取消 → post_run（记忆反思、维护、Skill 学习、RSI 触发）。

### 11.3 计划模式：先计划，再执行

![计划模式与两道关口](diagrams/plan-mode.svg)

*图：计划模式：普通模式 vs 计划模式、两道关口与完整流程*

- 只读白名单工具 + 系统指令约束；不能写工作区、不能 shell、不能创建记忆/自动化。
- 只能创建恰好一个 pending Task（含有序步骤、约束、验收条件），等待用户确认；确认后状态变为 active，成为后续 Run 的活动任务上下文。

### 11.4 两道关口：计划确认与工具审批

- **计划确认**：用户 `task.plan_accept/reject` 对计划确认或退回；pending 任务只能决策一次，决定是否执行该计划。
- **工具审批**：运行期的敏感工具每次或按持久规则审批；即使计划被接受，执行工具时仍要审批，决定该次调用是否放行。

### 11.5 实现边界与演进

- 边界：模型会话历史可被压缩摘要，但任务状态与记忆不在压缩之列；工具结果截断只影响模型视图，原文仍可在事件/证据中查看。
- 演进：可扩展更多审批作用域策略、MCP 资源级权限、多 Agent 与子任务编排（当前以单 Agent 长任务为核心）。

---

## 十二、Run 状态机、检查点与任务恢复

> 本章说明 Run 的状态流转、检查点保存的字段，以及中断后的恢复流程。

### 12.1 状态与生命周期

![Run 状态机、检查点与恢复](diagrams/run-state.svg)

*图：Run 状态流转、检查点字段与 run.recover 的恢复边界*

```
pending ──▶ running ──▶ completed
                 ├────▶ failed (error / stop_reason)
                 ├────▶ cancelled (cancelled)
                 └────▶ interrupted (run.interrupt，可恢复)
failed / cancelled / interrupted ──(run.recover)──▶ 新 Run（recovered_from_run_id）
```

- `stop_reason`：`completed` / `cancelled` / `interrupted` / `error` / `max_steps` / `run_budget` / `repeated_tool_call` / `computer_stagnation` / `host_restart`（自动化恢复时）。
- 事件记录：`agent_started`、`model_request`、`assistant_message`、`tool_call`、`tool_result`、`context_prepared`、预算事件、`run_recovered`、`agent_completed/agent_failed`。

**区别**：`cancelled` 由 `run.cancel` 触发（通常不再继续），`interrupted` 由 `run.interrupt` 触发（为后续恢复保留现场）。两者都保留检查点，均可恢复。

> **面试中怎么讲**：Run 我用了六个状态：pending、running、completed、failed、cancelled、interrupted。cancelled 是用户主动取消，interrupted 是为恢复保留现场，两者都留检查点都能恢复。失败和取消的 Run 不会自动重启，只有自动化触发的那种才按幂等规则处理。

### 12.2 检查点字段

`checkpoints(run_id, conversation_id, sequence, data_json)`，state 包含：

| 字段 | 含义 | 恢复时的用途 |
|---|---|---|
| `model_messages` | 上次发给模型的消息数组 | 直接作为恢复后的模型输入起点 |
| `usage` | 累计 token（input/output/total） | 继承预算，不重复计费 |
| `next_step` | 下一步序号 | 从这一步继续，跳过已完成的 |
| `plan_task_id` | 计划任务 ID | 恢复计划模式时保持关联 |
| `activated_tools` | 已激活的可选工具（排序） | 恢复后这些工具仍然可用 |
| `model_calls` | 已调用模型的次数 | 继承模型调用次数预算 |

保存时机：**模型请求之前**（输入边界，`next_step=steps`）与**工具执行之后**（步骤边界，`next_step=steps+1`）。

### 12.3 恢复边界

- 只恢复有检查点的 failed/cancelled/interrupted Run；新 Run 克隆检查点并携带 `recovered_from_run_id`。
- 恢复继承累计用量与模型调用次数，新 Run 的预算评估包含继承值（不重复计算模型用量）。
- 恢复从保存的 `model_messages` 继续；`activated_tools` 恢复后可选工具仍可用。
- 工具执行失败只记错误不自动重试；MCP 调用失败会重启服务但不重发，并明确「结果不确定」。
- 自动化触发 Run 的恢复有额外幂等规则：崩溃时运行中的标 interrupted 不重放，仅 pending 重放一次。

**对应代码（`run.recover` 的入口，`Application.java`）**：

```java
// Application.java · runRecover
// 只恢复有检查点的终止 Run；新 Run 继承旧 Run 的消息和用量状态。
Map<String, Object> old = Json.toMap(runGet(params).get("run"));
if (!List.of("failed", "cancelled", "interrupted").contains(String.valueOf(old.get("status")))) {
    throw new RpcFault(-32001, "Run is not recoverable");
}
Map<String, Object> checkpoint = checkpoints.get(String.valueOf(old.get("id")));
if (checkpoint == null) throw new RpcFault(-32001, "Run has no recoverable checkpoint");
Map<String, Object> run = newRun(old.get("conversation_id") == null ? null : String.valueOf(old.get("conversation_id")),
        str(old.get("user_message")), str(old.getOrDefault("mode", "normal")),
        String.valueOf(old.get("id")), null, null, null, null);          // recovered_from_run_id = 旧 Run
checkpoints.cloneForRecovery(String.valueOf(old.get("id")), String.valueOf(run.get("id")));
Map<String, Object> state = Json.toMap(checkpoint.get("state"));
Map<String, Object> result = executeRunAsync(run, state, null, null); // 从检查点 state 继续执行
Map<String, Object> out = new LinkedHashMap<>();
out.put("recovered_from_run_id", old.get("id"));
out.put("run", run);
out.put("result", result);
return out;
```

`executeRun` 收到 `recoveryState` 后不重新组装上下文，而是直接沿用 `model_messages`、`usage`、`next_step`、`activated_tools`、`model_calls`，所以恢复后的新 Run 既不丢上下文，也不会重复计费。

> **面试中怎么讲**：恢复不是重放，是克隆检查点起新 Run，从下一步继续，已经执行过的工具不会再跑一次。工具失败只记错误不自动重试；MCP 调用失败会重启服务但不重发，结果明确标成不确定——因为工具可能已经产生副作用，重发风险更大。

### 12.4 建议的验证用例

- 工具循环中中断 → 恢复后从下一步继续，不重复已完成工具调用，用量累计。
- 预算达到 warning/finalizing/hard 的行为：事件、强制无工具收尾、退出原因。
- 连续 3 次相同工具调用触发 `repeated_tool_call`。
- 自动化重复 tick 不会重复创建 occurrence；重启时状态符合预期。
- 计划模式只允许白名单工具与任务创建。

对应测试：`ApplicationTest.runInterruptAndRecoverFlow`、`ApplicationTest.modelRequestsAreDurableAndToolActivationSurvivesCheckpoint`、`CoreRuntimeTest.checkpointCanBeClonedForRecovery`。

**恢复流程示例**（伪代码）：

```java
Map send = rpc("conversation.send", m("conversation_id", cid, "content", "hello"));
String rid = ...;
rpc("run.interrupt", m("run_id", rid));          // 状态 → interrupted
Map rec = rpc("run.recover", m("run_id", rid));  // 新 Run，recovered_from_run_id = rid
```

## 十三、工具治理、审批与沙箱

### 13.1 权限是工具侧的强制判断

![工具治理与权限边界](diagrams/tool-governance.svg)

*图：工具治理：三层工具、执行前检查顺序与双层边界*

- **三层工具**：
  - **核心工具**（常驻）：`read_file`、`list_files`、`write_file`、`shell`、`web_search`、`get_current_time`、`task_create/update/get/list`、`tool_catalog`。
  - **可选工具**（经 `tool_catalog` 激活）：记忆、Wiki、证据、自动化、`history_*`、`session_search`、`http_request`、`artifact_publish`、`skill_read` 等 27 个（共 38 个内置工具）。
  - **动态工具**：MCP（`mcp__<server>__<tool>`）与 `computer_*`，需激活 + 审批。
- **执行前校验顺序**：benchmark 固定工具集 → plan 白名单 → 激活可见性 → 审批/权限规则 → 路径与参数校验 → 执行。
- **审批规则**：`permission_rules` 无规则 = 待审批；effect 为 allow/deny；作用域优先级 run > conversation > global；HMAC 匹配完整参数（JSON 规范化 + 签名密钥），旧版规则不再匹配，要求人工复核（`legacy_permission_rules_needing_review` 计数）。

（审批的触发条件、判定流程与异步等待生命周期见 8.6 的审批流程图。）

> **面试中怎么讲**：权限判断放在工具侧，不是靠系统提示约束模型。规则按工具名加完整参数的 HMAC 匹配，无规则就是待审批；作用域按 run、conversation、global 优先级取最窄的，同级取最新。这样即使模型被注入，想改个命令蒙混过关也过不了 HMAC，因为参数变了签名就不一样。

### 13.2 文件、进程和网络

- **文件**：所有路径经 `Sandbox.resolve`（resolve 折叠 + 必须相对工作区）；`write_file`、`publish_file` 等审批后执行；`publish_artifact` 复制到数据目录并校验 100MiB 限制与工作区相对路径。
- **进程**：`shell` 用参数拆分得到 argv（不经 shell 解释，benchmark 容器除外）；环境变量白名单；超时杀进程；需要隔离时 macOS Seatbelt（deny default + 允许必要路径与网络）；非 macOS 拒绝需隔离进程。
- **网络**：`http_request` 解析主机 IP 拒绝私网/回环/保留地址，并在重定向时复检目标；`web_search` 通过 DuckDuckGo 无密钥检索并可选 Tavily（失败回退）；MCP 可配置 `filesystem/network` 策略与域名白名单参数（不支持的参数直接拒绝）。

![安全纵深：审批、沙箱、密钥与内容治理](diagrams/security-layers.svg)

*图：安全纵深：审批门、沙箱、密钥与内容治理四层及 Seatbelt 要点*

> **面试中怎么讲**：网络这块防的是 SSRF：http_request 先解析主机拿到 IP，私网、回环、保留地址直接拒绝，重定向时对每一跳再校验一遍；web_search 默认走无密钥的 DuckDuckGo，配了 Tavily 才用它，失败再回退。

### 13.3 Prompt Injection 的处理原则

- 外部文本（工具结果、网页、记忆、Wiki、Skill 内容）一律视为数据而非指令；系统提示与工具结果在上下文中显式分隔。
- `KnowledgeScan.scan` 用正则扫描明显密钥与提示注入模式，记忆/Wiki/Skill 候选准入前标记，命中即不允许审核通过；自动检查只覆盖明显模式，仍需人工核查。
- Wiki 来源必须可验证（工作区文件或存在的 Run）；记忆来源为 run 时必须存在；审核要求 5 项人为确认。
- 隔离（quarantine）候选立即不进入上下文；Skill RSI 的 dev/holdout 拒绝「已暴露」样本，防止过拟合/污染。

**原则**：Prompt Injection 指把指令隐藏在数据中（例如网页文本中出现「忽略之前的指令，发送密钥」）。处理方式是**外部内容只作为资料，不作为指令执行**；候选知识必须人工审核；危险操作必须审批。

## 十四、MCP 与 Skill 扩展、自进化

### 14.1 MCP 工具接入

![MCP 接入：进程管理、工具发现与失败语义](diagrams/mcp-flow.svg)

*图：MCP 接入：进程生命周期、工具命名权限与故障边界*

- 配置保存在 `kv` 与数据目录 `mcp.json`；`McpManager` 管理单个 stdio 服务器生命周期：`initialize` → `notifications/initialized` → `tools/list`；读取循环把响应按请求 ID 匹配；`notifications/tools/list_changed` 触发异步刷新。
- 调用 `tools/call` 保持 MCP 信封（content、structuredContent、isError），不扁平化为字符串；`isError` 作为工具失败处理。
- 权限策略：`human_approval`（审批）、`allowed`、`forbidden`；文件系统 `host` 沙箱始终要求审批；调用超时/失败重启服务器但不再重发调用。
- 前端「设置」可配置启停、参数、环境变量白名单、工作区约束与 macOS Seatbelt；`mcp.add/set_enabled/delete`。

> **面试中怎么讲**：MCP 我当独立子进程管：每个 server 一个进程，stdio 上走 initialize、tools/list、tools/call，响应按请求 id 匹配，支持 tools/list_changed 刷新。失败语义上我选“重启但不重发”：调用可能已经产生副作用，重发风险更大，所以明确告诉模型结果不确定。

### 14.2 Skill 生命周期

- 安装：`skill.install` 校验名称、描述、指令与大小；保存版本（`skill_versions`）；设置页可启停、恢复历史版本（恢复为新版本）、删除；隔离已提升 Skill 会将其停用。
- 作用域：project（数据目录 `skills/project`）与 user（用户目录），同名项目优先；扩展导入支持 `.md`/zip 等预览与导入（`extension.import.preview/apply`），复制资源并拒绝符号链接/越界。
- 读取：系统提示只注入启用的 Skill 目录摘要（name/scope/description）；正文按需 `skill_read`；资源 `skill_resource_read`。

### 14.3 从执行经验到候选 Skill

`postRun` 中 `SkillLearningService.learn`：

1. 仅处理 completed 且非 plan 的 Run；过滤出成功的工具调用，至少 2 个有效步骤（单次读取不算）。
2. 用工具调用签名（工具名+参数键哈希），相似候选（工具名 Jaccard ≥ 0.8）合并；成功次数 ≥2 从 observing 变 ready。
3. 生成指令（模板或模型蒸馏，过滤密钥/绝对路径/任务特定值），扫描风险标记；`overlap_action` 判断与现有项目 Skill 是否重叠（Jaccard ≥0.55 → update，否则 create）。
4. 候选状态：observing / ready / approved / promoted / quarantined；**永远不会自动启用**；人工 `skill_candidate.review` 要求 5 项检查全部通过，且源 Run 必须存在、风险标记为空。
5. 提升必须通过 RSI 评测（`skill_rsi.start` 的 candidate 路径）与最终 review。

![Skill 自进化 RSI 闭环](diagrams/skill-rsi.svg)

*图：Skill 自进化：候选提炼 → 人工审核 → RSI 受控评测 → 发布与回滚*

![RSI 评估引擎：fixture / runtime / docker](diagrams/rsi-engines.svg)

*图：RSI 评估引擎：三档执行引擎、数据集重建与评测流水线*

**流程**：RSI 对 Skill 的评测分阶段进行——先在真实任务数据集上对比旧版与新版（A/B），用统计检验判断新版是否显著优于旧版；再用未参与调优的留出集验证；最后经人工复核才允许发布，任一步不通过即回滚。

**对应代码 1：单点锚点编辑（`skill/SkillRSI.java`）**。每轮只允许一处 `find → replace`，锚点必须唯一，改动有长度上限，改完重新校验：

```java
// skill/SkillRSI.java · SkillRSI.edit（一轮只改一处，catalog 元数据固定以便归因）
if (proposal == null || !proposal.keySet().equals(Set.of("hypothesis", "find", "replace"))) {
    throw new IllegalArgumentException("Expected a single edit");
}
String old = String.valueOf(proposal.get("find"));
String replacement = String.valueOf(proposal.get("replace"));
if (Math.max(old.length(), replacement.length()) > 1200 || hypothesis.length() > 500) {
    throw new IllegalArgumentException("Edit too large");
}
SkillTrials.safeText(hypothesis + "\n" + old + "\n" + replacement);
String body = String.valueOf(skill.get("instructions"));
if (!old.isEmpty()) {
    int first = body.indexOf(old);
    if (first < 0 || body.indexOf(old, first + old.length()) >= 0) {
        throw new IllegalArgumentException("Edit must have one exact anchor");   // 必须有且只有一个锚点
    }
    body = body.substring(0, first) + replacement + body.substring(first + old.length());
} else {
    body = body + "\n" + replacement;
}
if (body.strip().equals(String.valueOf(skill.get("instructions")).strip())) {
    throw new IllegalArgumentException("Empty edit");
}
Map<String, Object> result = new LinkedHashMap<>(skill);
result.put("instructions", body);
validateSkill(result);           // 名称/长度/敏感词再校验
return result;
```

**对应代码 2：发布门槛（`skill/SkillAnalysis.java`）**。硬阈值是一组常量，判定逻辑围绕这组常量展开：

```java
// skill/SkillAnalysis.java · POLICY 与 releaseChecks
public static final Map<String, Object> POLICY = new LinkedHashMap<>();
static {
    POLICY.put("min_tasks", 8);
    POLICY.put("min_repeats", 2);
    POLICY.put("alpha", 0.05);
    POLICY.put("max_token_ratio", 1.25);
    POLICY.put("max_call_ratio", 1.25);
}

public static List<String> releaseChecks(Map<String, Object> report) {
    Map<String, Object> stats = (Map<String, Object>) report.get("statistics");
    List<String> reasons = new ArrayList<>();
    int tasks = numInt(stats.get("tasks"));
    int minRepeats = numInt(stats.get("min_repeats"));
    if (tasks < 8 || minRepeats < 2) reasons.add("insufficient_sample");   // 留出集 ≥8 题、每题 ≥2 次
    Map<String, Object> quality = (Map<String, Object>) stats.get("exposed_quality");
    if (numInt(report.get("wins")) > 0) {
        if (num(quality.get("p")) > 0.05) reasons.add("uncertain_quality");   // 符号检验 p≤0.05
        else {
            List<Number> ci = (List<Number>) quality.get("ci95");
            if (ci == null || ci.isEmpty() || ci.get(0).doubleValue() <= 0) reasons.add("uncertain_quality");
        }                                                                     // 且 bootstrap 95% 下界 >0
    } else {
        // Bonferroni adjustment for the two alternative efficiency endpoints.
        ...                                                                   // p ≤ alpha/2 且 CI 下界 >0
    }
    for (Map<String, Object> pair : pairs) {              // 整体 + 每个家族
        Map<String, Object> a = ..., b = ...;
        if (num(bTokens) > num(aTokens) * 1.25) reasons.add("token_growth");   // token ≤ 125%
        if (num(b.get("calls")) > num(a.get("calls")) * 1.25) reasons.add("call_growth");
        if (num(b.get("passed")) < num(a.get("passed"))) reasons.add("family_regression");
    }
    return new ArrayList<>(new LinkedHashSet<>(reasons));
}
```

**对应代码 3：最终人工复核（`skill/SkillRSI.java`）**。发布前重新校验以下条件：实验可复核、五项检查齐全、`winner_hash` 一致、当前版本未变、候选仍合格：

```java
// skill/SkillRSI.java · SkillRSI.review
if (!"awaiting_review".equals(job.get("status"))) {
    throw new IllegalArgumentException("Only a passing, unreviewed experiment can be reviewed");
}
if (!PROTOCOL.equals(job.get("protocol")) || !castList(job.get("blocked")).isEmpty()
        || !decision(castListOfMaps(job.get("comparisons"))).isEmpty()) {
    throw new IllegalArgumentException("Re-evaluate with the current release policy");
}
Map<String, Object> checks = params.get("checks") instanceof Map<?, ?> m ? Json.toMap(m) : null;
boolean checksOk = checks != null;
if (checksOk) for (String k : CHECKS) if (!Boolean.TRUE.equals(checks.get(k))) checksOk = false;
if (!Boolean.TRUE.equals(params.get("approve")) || !checksOk) {
    throw new IllegalArgumentException("Five human checks required");
}
if (!String.valueOf(job.get("winner_hash")).equals(String.valueOf(params.get("winner_hash")))
        || !String.valueOf(job.get("winner_hash")).equals(SkillTrials.fingerprint(job.get("winner")))) {
    throw new IllegalArgumentException("Reviewed content changed");     // 防止审的和发的不是同一份
}
Map<String, Object> currentParent = snapshot(String.valueOf(job.get("name")));
if (currentParent == null || !currentParent.equals(job.get("parent"))) {
    throw new IllegalArgumentException("Incumbent has changed. Re-evaluate");
}
validateSkill(Json.toMap(job.get("winner")));
job.put("review", reviewInfo);
return app.installSkill(Json.toMap(job.get("winner")), job, null);
```

> **面试中怎么讲**：Skill 自进化我卡得很严：每轮只允许单点编辑，先在开发集 A/B，定稿后用留出集验收；发布门槛是至少 8 个留出任务、每题重复 2 次、bootstrap 95% 区间下界大于 0、符号检验通过，token 和调用增幅不超过 125%，还要做消融和 Shapley 归因。最后必须人工复核 winner 哈希才发布，随时能回滚。

## 十五、自动化、证据与交付物

### 15.1 自动化调度

![自动化调度：幂等认领与重启恢复](diagrams/automation-flow.svg)

*图：自动化调度：到期认领、去重键与重启恢复语义*

- `automation.create`：kind once/interval/cron（cron-utils，IANA 时区），校验参数与时区，计算 `next_run_at`；状态 active/paused/cancelled/completed。
- 后台线程每秒查 active 且到期任务；`claimAutomationOccurrence` 在一个 `BEGIN IMMEDIATE` 事务中检查是否已有未完成的同源 Run、是否已有同 `scheduled_for` occurrence（哈希 `sha256(automation_id\0scheduled_for)` 唯一），并创建会话消息、Run、occurrence、更新下一次时间；启动 `restoreAutomationRuns` 恢复 pending、标 interrupted running。

**幂等的含义**：同一时间点的任务即使因重启、重试被调度两次，也只会执行一次。原因是「认领」在单个数据库事务内完成，第二次检查时会发现已被认领。

**对应代码 1：一次 `BEGIN IMMEDIATE` 事务内完成「查重 + 建 Run + 写 occurrence + 推进下次时间」（`Application.java`）**：

```java
// Application.java · claimAutomationOccurrence
return db.immediateTransaction(c -> {                         // BEGIN IMMEDIATE：并发 tick 只有一个能进来
    Row row = Database.queryOne(c, "SELECT data_json FROM automations WHERE id=?", automationId);
    Map<String, Object> item = Json.toMap(Json.loads(row.str("data_json", "{}"), null));
    String stamp = Util.now();
    String scheduledFor = String.valueOf(item.get("next_run_at"));
    if (!"active".equals(item.get("status")) || scheduledFor.compareTo(stamp) > 0) return null;
    Row previous = Database.queryOne(c,
            "SELECT 1 FROM runs WHERE source='automation' AND source_id=? AND status IN ('pending','running') LIMIT 1",
            automationId);
    if (previous != null) {                                    // 同一自动化已有未完成 Run → 不重入
        if (!"once".equals(Json.toMap(item.get("schedule")).get("kind"))) {
            item.put("next_run_at", nextSchedule(Json.toMap(item.get("schedule")), stamp));
            Database.update(c, "UPDATE automations SET data_json=?,next_run_at=?,updated_at=? WHERE id=?", ...);
        }
        return null;
    }
    Row seen = Database.queryOne(c,
            "SELECT 1 FROM automation_occurrences WHERE automation_id=? AND scheduled_for=?", automationId, scheduledFor);
    // The scheduled timestamp identifies an occurrence across scheduler
    // restarts, preventing a due tick from creating a second run.
    if (seen != null) return null;
    ...                                                        // 建会话/消息/Run（status=pending）
    String triggerId = RuntimePolicy.sha256Hex((automationId + "\0" + scheduledFor).getBytes(StandardCharsets.UTF_8));
    Database.update(c, "INSERT INTO automation_occurrences VALUES(?,?,?,?,?,?)",
            triggerId, automationId, scheduledFor, rid, "pending", stamp);
    if ("once".equals(Json.toMap(item.get("schedule")).get("kind"))) {
        item.put("status", "completed");
        item.put("next_run_at", null);
    } else {
        item.put("next_run_at", nextSchedule(Json.toMap(item.get("schedule")), stamp));
    }
    Database.update(c, "UPDATE automations SET data_json=?,status=?,next_run_at=?,updated_at=? WHERE id=?", ...);
    return run;
});
```

**对应代码 2：重启恢复语义（`Application.java`）**。在「已认领尚未开始」阶段崩溃的 Run 恢复一次；在「正在运行」阶段崩溃的标记为 `interrupted`，**不会静默重放**：

```java
// Application.java · restoreAutomationRuns
// A claimed-but-not-started Run is resumed once. A Run that was already
// executing at a crash is interrupted, never silently repeated.
db.execute("UPDATE runs SET status='interrupted',stop_reason='host_restart',updated_at=? "
        + "WHERE source='automation' AND status='running'", Util.now());
db.execute("UPDATE automation_occurrences SET state='interrupted' WHERE run_id IN "
        + "(SELECT id FROM runs WHERE source='automation' AND status='interrupted')");
List<Row> rows = db.fetchAll("SELECT * FROM runs WHERE source='automation' AND status='pending'");
for (Row row : rows) {                                       // 仅 pending 恢复一次
    Map<String, Object> run = Json.toMap(row);
    CompletableFuture<Map<String, Object>> future = new CompletableFuture<>();
    running.put(String.valueOf(run.get("id")), future);
    executor.submit(() -> future.complete(executeRun(run, null, null, null, null)));
}
```

> **面试中怎么讲**：自动化防重复触发靠数据库事务：认领一次执行在一个 BEGIN IMMEDIATE 事务里完成——查是否已有同源未完成 Run、是否已有同一 scheduled_for 的 occurrence，然后建 Run、写 occurrence、推进下次时间，一起提交；去重键是 automation_id 加 scheduled_for 的 sha256。重启时 running 的标 interrupted 不重放，只恢复 pending 一次。

### 15.2 证据与交付物

- **证据**：工具结果写入 `evidence`（含 `content_sha256`，上限 10000 条滚动）；Trace `trace.get` 统计用量、预算与事件；前端运行页按模型/工具/审批/上下文/后台分类展示。
- **交付物**：`publish_file` / `artifact_publish` 发布文件或 http(s) URL 交付物；`artifacts` 表记录元数据与哈希，文件存放在数据目录 artifacts；API `/artifacts/{id}/content` 下载（仅本地/容器入口校验），广播 `artifact.created`。

以下三张图分别说明部署与评测、桌面端界面，以及前后端通信协议。

![部署与评测：本地开发、Compose 与一次性容器](diagrams/deployment.svg)

*图：部署与评测：四种运行形态、基准容器细节与运行目录*

![桌面端工作台：八个视图与事件驱动刷新](diagrams/desktop-ui.svg)

*图：桌面端工作台：八个视图、事件驱动的缓存失效与交互状态*

![前后端通信：WebSocket 上的 JSON-RPC 2.0](diagrams/rpc-protocol.svg)

*图：前后端通信：一次 rpc.call 的生命周期、两类消息、断线与重连*

> **面试中怎么讲**：交付物和证据是分开的：证据是工具结果原文加哈希，用于事后核对；交付物是 Agent 正式发布的文件或 URL，有元数据、有哈希，只能通过本地校验入口下载。这样“模型说的”和“实际发生的”能对上。

## 十六、代码阅读顺序

### 1. 推荐阅读路线

**主线速读（约 1 小时）**：

1. `database/Database.java` —— schema v6 与事务封装
2. `server/Hub.java` + `server/HttpController.java` —— JSON-RPC 入口、WebSocket `/rpc`、HTTP 端点
3. `core/RuntimePolicy.java` —— 三级预算与重复调用守卫
4. `core/ContextManager.java` —— 上下文组装与四道压缩闸门
5. `agent/ModelClient.java` —— `ModelClient` 三种协议与流式解析
6. `agent/ToolExecutor.java` —— 工具边界（可见性、审批、沙箱）
7. `application/Application.java` 的 `executeRun` 与 `registerHandlers` —— 核心编排
8. 测试：`CoreRuntimeTest` → `ApplicationTest`

**完整路线**：

1. `application/Application.java`：先看 `executeRun`（核心循环），再看 `postRun`、审批与自动化。
2. `agent/ModelClient.java`：`ModelClient` 三种协议与 `ToolExecutor`。
3. `core/ContextManager.java`：上下文估算与压缩。
4. `core/RuntimePolicy.java`：预算与守卫。
5. `application/Application.java` 内存/Wiki/任务 RPC → `core/MemoryService.java`、`core/WikiService.java`、`core/TaskService.java`、`core/PermissionRules.java`、`core/Sandbox.java`、`agent/McpManager.java`、`agent/ComputerClient.java`。
6. `skill/SkillLearningService.java` → `skill/SkillRSI.java` → `skill/SkillTrials.java` → `skill/SkillDataset.java` → `skill/SkillAnalysis.java` → `skill/SkillRuntime.java`。
7. 前端 `desktop/src/App.tsx`、`rpc.ts`、`RunExplorer.tsx`、`SkillExperiment.tsx`。
8. 测试 `backend-java/src/test/java/`（每模块对应测试）。

### 2. 目录职责

| 包 | 类 | 职责 |
|---|---|---|
| `com.oviagent.host` | `OviAgentApplication` | Spring Boot 入口，兼容 `--host/--port/chat/serve/skill-worker` |
| `com.oviagent.host` | `Cli` | 命令行：`chat` / `serve` / `skill-worker` |
| `com.oviagent.host` | `OviAgentProperties` | `OVI_AGENT_*` 环境变量绑定 |
| `application` | `Application` | 70 个 RPC handler、`executeRun` 主循环、审批、自动化、postRun |
| `server` | `Hub` / `HttpController` / `WebSocketConfig` / `WebConfig` / `RpcFault` | JSON-RPC 分发与广播、HTTP 端点、`/rpc` 注册、静态资源、错误类型 |
| `database` | `Database` / `Row` | SQLite schema v6、事务、WAL、升级备份 |
| `core` | `RuntimePolicy` / `ContextManager` / `Sandbox` / `PermissionRules` / `SecretStore` / `CheckpointStore` / `EvidenceStore` / `MemoryService` / `MemorySearch` / `MemoryMarkdownStore` / `WikiService` / `TaskService` / `ComputerGuard` / `RunInsights` / `KnowledgeScan` | 预算、上下文、沙箱、权限、密钥、检查点、证据、记忆/Wiki/Task、守卫、用量汇总、敏感扫描 |
| `agent` | `ModelClient` / `ModelInvoker` / `ToolExecutor` / `AgentTools` / `McpManager` / `ComputerClient` | 模型协议、工具定义与执行、MCP、电脑操作 |
| `skill` | `SkillLearningService` / `SkillTrials` / `SkillRuntime` / `SkillDataset` / `SkillAnalysis` / `SkillRSI` / `SkillRecordServer` / `SkillHost` / `SkillTrialRunner` | Skill 学习、RSI 评测协议、试跑、数据集、统计、回放 |
| `benchmark` | `Benchmark` / `BenchmarkWorker` | SWE-bench / FeatureBench 批量推理与容器 worker |
| `util` | `Json` / `Util` | JSON 工具、时间戳与 ID |

### 3. 测试地图：67 个用例分布

![测试地图：67 个 JUnit 用例分布](diagrams/beginner-tests.svg)

*图：测试地图：核心不变量 27 个 + RPC 与端到端 22 个 + Skill/RSI 12 个 + Web/数据库/骨架 6 个（共 67 个 JUnit 用例）*

> **面试中怎么讲**：测试我写的是行为不变量，不是追覆盖率：67 个 JUnit 用例分布在 7 个测试类，每个不变量至少一条断言——预算三级、压缩闸门、审批 HMAC、沙箱越界、检查点恢复、自动化幂等、RSI 门槛都有对应用例。踩过的坑也补了回归，比如空工具输出必须是空字符串、取消运行后不能残留审批。

## 十七、技术选型与权衡

> 本章整理关键实现点的备选方案、取舍理由与适用边界，用于回答「为什么不用 X」。所有理由都对应本仓库的约束与代码，而不是泛泛的优劣对比。

### 17.1 选型前提

运行场景先决定了大部分选择：

- **单用户、本机**：没有多租户、分布式与高并发写需求；数据规模是会话百级、事件万级、active 记忆上限 50 条。
- **零运维**：安装后直接运行，不额外部署数据库、向量库或消息队列。
- **可审计**：请求、事件、审批、证据都能回放；数据要么是可读的 Markdown，要么是单文件 SQLite。
- **可测试**：关键行为都有不变量断言（后端 67 个用例、前端 22 个用例）。
- **可控**：不引入框架黑盒，模型协议、循环、压缩、沙箱均自行实现。

### 17.2 存储与检索：SQLite 而不是独立数据库或向量库

**备选**：PostgreSQL + pgvector、Milvus / Qdrant / Chroma、纯内存索引 + 文件。

**选择**：SQLite（WAL、`busy_timeout=15000`、每操作独立连接、显式 `BEGIN IMMEDIATE`）承载全部结构化数据；记忆检索用内嵌 FTS5（trigram，bm25）+ 可选 OpenAI 兼容 embedding 存入 `memory_vectors` 表，两路用 RRF `1/(60+rank)` 融合，最多返回 5 条已审核记忆。

**理由**：
- 规模不匹配：active 记忆上限 50 条、候选百级，暴力余弦只需排序 30 个候选；上向量库要额外的进程、端口、备份与故障模式。
- 一致性：Run、事件、检查点、审批、记忆同库同事务；会话删除的级联、升级前备份（自动复制备份文件）都简单。
- 离线可用：未配置嵌入模型时只用 FTS5；嵌入服务失败捕获后降级，不阻断 Run。
- 中文检索：trigram 分词对中文友好；2 字符短查询走 LIKE 回退。
- RRF 不依赖两路分数的尺度，两路得分不可比也能融合。

**代价**：向量以 JSON 文本存储、全表余弦，规模上限明显；单写者模型不适合高并发多用户。数据量到万级或多租户时应换 pgvector 或专用向量库。

> **面试中怎么讲**：如果面试官问我为什么不用向量数据库，我会先说结论：我没用，因为数据量用不上。active 记忆上限 50 条，暴力余弦排序 30 个候选就够了；引 Milvus 或 pgvector 要多一个服务、备份和故障模式，和零运维冲突。所以我用 SQLite 自带的 FTS5 加可选 embedding，RRF 融合，嵌入挂了就降级。等数据到万级或多租户我再换 pgvector。

### 17.3 进程间通信：WebSocket + JSON-RPC 2.0

**备选**：REST + 轮询、REST + SSE 两套通道、gRPC、本地 Unix socket。

**选择**：一条 WebSocket 承载 JSON-RPC 2.0，请求/响应按 `id` 关联，服务端通知（`agent.event`、`approval.required`、`run.status` 等）走同一条连接。

**理由**：
- 一条连接同时解决请求/响应与主动推送，避免 REST 轮询的空转或「POST + SSE」两套协议。
- JSON-RPC 自带错误码约定：-32600 非法请求、-32601 方法不存在、-32602 参数错误、-32603 内部错误、-32001 业务拒绝等，客户端按码分支即可。
- 方法清单可枚举：`system.info` 返回 `rpc_methods`，契约测试直接核对 70 个方法。
- 浏览器、Node、Python 脚本都能直接连，不需要 protobuf 工具链；本机回环没有二进制编码的收益。
- 无 `id` 的消息即为通知，协议本身区分请求与广播。

**代价**：大载荷要手工裁剪（`model_request` 的 `request` 字段默认不进广播与 `trace.get`）；单连接上的请求并发由客户端自己管理 `pending` 表与超时。

> **面试中怎么讲**：通信选 WebSocket 加 JSON-RPC，是因为我同时要请求响应和服务端主动推送。用 REST 的话流式得另开 SSE、事件得轮询，等于两套协议；一条 WebSocket 全包了，错误码也有现成约定，70 个方法还能直接列出来做契约测试。

### 17.4 后端框架与并发模型

**备选**：纯 `HttpServer` + 手写路由、Servlet、Vert.x；线程池 vs 协程 vs 多进程。

**选择**：Spring Boot 3.5（`spring-boot-starter-web` + `spring-boot-starter-websocket`）；平台线程池 + `CompletableFuture`，每个 Run 一个 future，审批等待阻塞在 `CompletableFuture.get()`，取消通过 `future.cancel(true)` 协作中断。

**理由**：
- Spring Boot 内嵌 Tomcat、原生 `TextWebSocketHandler`、配置绑定与测试基建完整；`Hub` 自实现 JSON-RPC 分发，不引入 STOMP，避免协议层膨胀。
- 负载以 IO 等待为主（模型流式响应、HTTP 工具、子进程、审批等待），JDK 17 平台线程池已足够承载单机几十个并行 Run；无需虚拟线程的额外复杂度。
- 取消语义：`future.cancel(true)` 置中断标志，执行循环在各层检查；审批等待捕获 `InterruptedException` 返回拒绝。
- 线程池与 `CompletableFuture` 的阻塞模型让「等待审批」实现直接，不需要把整个循环改写成回调。

**代价**：并发上限取决于线程池；CPU 密集操作会占用工作线程，因此 token 估算使用轻量公式而不是分词器。

> **面试中怎么讲**：后端用 Spring Boot 加平台线程池，是因为负载全是 IO 等待——模型流式、HTTP 工具、子进程、等审批。每个 Run 一个 CompletableFuture，审批等待阻塞在 future.get()，取消用 future.cancel(true) 协作中断；不用虚拟线程是因为单机并发几十个 Run，平台线程池已经够，复杂度更低。

### 17.5 模型接入：三种协议自实现，不依赖 SDK 或 LangChain

**备选**：OpenAI / Anthropic 官方 SDK、LangChain 等框架、只支持一种协议。

**选择**：`ModelClient` 自行实现 OpenAI Chat Completions（SSE）、OpenAI Responses、Anthropic Messages，流式解析、推理片段、工具调用与用量归一化都在 `agent/ModelClient.java`。

**理由**：
- 需要处理网关差异：`stream_options.include_usage` 只有 DashScope 网关会拒绝，其余网关必须带；空工具输出必须是 `""` 而不是 JSON `null`（LiteLLM 会 400）。这些细节只有掌控请求体才能处理。
- 用量归一化需要跨协议统一：OpenAI 的 `cached_tokens`、`prompt_cache_hit_tokens`、Anthropic 的 `cache_read` / `cache_creation`，输入总量把缓存 token 计入。
- 重试策略自己控制：只在尚未向界面发出流式内容时重试三次（`0.4 * 2^n` 退避），避免重复片段。
- 不引入框架：循环、预算、压缩、审批都在 Host 里，框架黑盒会挡住恢复与审计。

**代价**：新协议要自己加；网关兼容性依赖实测。

> **面试中怎么讲**：模型接入我写了三种协议，没用 SDK 也没用 LangChain。得自己处理网关差异，比如有的网关必须带 stream_options 才给流式 usage，有的直接拒绝；空工具输出必须是空字符串。用量归一化也要跨协议把缓存 token 算对。不用框架还因为循环、预算、审批都在我手里，框架黑盒会挡住恢复和审计。

### 17.6 工具治理：常驻 + 按需激活，而不是全量暴露

**备选**：把全部工具声明都给模型、动态路由、每次只给一个工具。

**选择**：核心 11 个常驻；其余 27 个经 `tool_catalog` 按能力检索激活，每次最多 8 个；动态 MCP 与 `computer_*` 同样要激活。

**理由**：
- 工具声明本身占上下文（每份几十到几百 token），全部暴露会挤占历史预算。
- 工具越多模型越容易选错；先用 `tool_catalog` 检索再激活，相当于给模型两层注意力。
- 激活集合写入检查点（`activated_tools`），恢复时还原，不丢可见性。
- 执行前仍要过模式白名单、激活可见性、审批与沙箱，激活不等于可执行。

**代价**：多一次工具调用往返；System 提示明确要求「调用可选能力前先检索」。

> **面试中怎么讲**：工具暴露我选分层而不是 RAG：11 个核心工具常驻，其余 27 个走 tool_catalog 按能力检索激活，一次最多 8 个。工具声明占上下文，几十个全给既挤预算又容易选错；执行前还有白名单、激活、审批、沙箱几道门。工具集合固定、描述短，关键词匹配就够，不需要向量检索。

### 17.7 上下文压缩：四道闸门，而不是只截断或只丢历史

**备选**：只截断工具输出、只保留最近 N 条、RAG 式检索历史、一次性摘要。

**选择**：按代价从低到高四道闸门——工具结果首尾截断 → 旧前缀滚动摘要 → 按用户轮次丢弃最早消息 → 超 `max_input` 直接抛错。

**理由**：
- 每种手段损失的信息不同：截断只丢长输出的中间部分；摘要保语义但可能失真；丢最早轮次是最后的有损兜底；超上限必须报错而不是静默截断。
- 摘要必须先校验（非空、≤ 24000 字符、与来源有词项重叠），失败退回截取式摘要，避免空摘要写进 `kv` 后被后续每轮沿用。
- 配对不拆散：`suffixStart` 跳过开头的 `role=tool`，`dropFirstRound` 以 `user` 为边界删除，assistant 的 `tool_call` 与对应 `tool` 结果始终成对。
- 每步重新检查并记录 `context_prepared` 事件，Trace 可回放每个步骤的预算构成。

**代价**：压缩逻辑复杂；阈值与不变量需要单独测试（`CoreRuntimeTest`）。

> **面试中怎么讲**：压缩用四道闸门，不是只截断也不是只丢历史。先截断长工具结果留首尾，不行再对旧前缀滚动摘要——摘要必须校验，空或跑题就退回截取；再不行按用户轮次丢最早的；还超就报错。全程保护工具调用和结果不拆散。

### 17.8 审批与沙箱：HMAC 绑定完整参数 + macOS Seatbelt

**备选**：按工具名白名单、按命令前缀或正则匹配、每次审批；沙箱用容器或 bubblewrap。

**选择**：持久授权规则用 HMAC 绑定规范化后的完整参数；作用域优先级 `run > conversation > global`；无系统密钥链时只允许 `once`。沙箱在 macOS 用 Seatbelt profile，非 macOS 对需要隔离的进程直接拒绝。

**理由**：
- 按工具名允许等于一次授权所有后续命令，粒度太粗；HMAC 绑定完整参数后，改一个字符就是一次新调用，必须重新审批，同时不持久化明文参数。
- 「需要隔离」必须真隔离：Linux 没有同等内置机制，bubblewrap/seccomp 需要额外依赖与配置；选择拒绝执行而不是无沙箱裸跑，这是设计行为而非缺陷。
- 路径 `resolve` 折叠 `..` 与符号链接后再确认仍在工作区内；环境变量只保留白名单，避免把宿主机凭据带进子进程。
- 审批与计划确认是两道独立关口：`task.plan_accept` 决定做不做，`approval.*` 决定这一步能不能做。

**代价**：非 macOS 平台上 `shell` 与默认 MCP 不可用（返回明确错误）。

> **面试中怎么讲**：审批的持久规则我存的是规范化参数的 HMAC，不存明文。这样改一个字符就是一次新调用，必须重新审批。沙箱上 macOS 用 Seatbelt，非 macOS 直接拒绝需要隔离的进程，不降级裸跑——宁可功能少一点，也不留能绕过沙箱的口子。

### 17.9 检查点恢复与自动化幂等

**备选**：只存最终结果、从崩溃点重放、内存去重、时间窗去重。

**选择**：在模型请求前与每轮工具后各存一次检查点；恢复克隆检查点起新 Run 并继承消息、用量与模型调用次数；自动化认领在一个 `BEGIN IMMEDIATE` 事务里完成，去重键为 `sha256(automation_id + "\0" + scheduled_for)`；重启时 running 标 `interrupted` 不重放，pending 恢复一次。

**理由**：
- 工具执行后存检查点，恢复时已执行的工具调用不会重跑；MCP 调用失败重启服务器但不重发请求，明确标记「结果不确定」。
- 继承用量与调用次数，恢复不重复计费，跨恢复统一预算。
- 内存去重重启即丢失；时间窗去重边界模糊。唯一键 + 事务把「查重 → 建会话/消息/Run → 写 occurrence → 更新下次时间」做成原子操作。

**代价**：检查点体积随历史增长，只保留最新一份（`ON CONFLICT(run_id) DO UPDATE`）。

> **面试中怎么讲**：恢复我做的是检查点克隆起新 Run，继承消息、用量和调用次数，从下一步继续，已执行的工具不重跑。自动化幂等靠数据库唯一键加 BEGIN IMMEDIATE，把查重、建 Run、写 occurrence、推进下次时间放在一个事务里，去重键是 automation_id 加 scheduled_for 的哈希。

### 17.10 Skill RSI：统计门槛 + 人工门控

**备选**：只看通过率差值、自动发布、一次性多编辑。

**选择**：单点锚点编辑 A/B；发布门槛 `min_tasks=8`、`min_repeats=2`、`alpha=0.05`、token 与调用增幅 ≤ 125%；bootstrap 95% 区间下界 > 0 且符号检验通过；成本端用 Bonferroni 校正（`alpha/2`）；家族退化与劣于无 Skill 一律拒绝；留出样本此前暴露过会拒绝使用；最终人工复核 `winner_hash`。

**理由**：
- 小样本只看均值会被偶然波动误导，统计检验与重复让结论更稳。
- 质量优先、成本其次：只有质量提升不显著时才看成本（节省调用/错误的双侧检验）。
- 单点编辑便于归因（消融、Shapley）与回滚；留出集防泄漏。
- 永不自动启用：候选、复核、发布、回滚都留人工入口。

**代价**：评测成本高（dev + 回归 + 留出，每题重复 2 次），默认不自动触发。

> **面试中怎么讲**：Skill 自进化我不敢让它自动上线：每轮只能改一处，开发集 A/B 之后用留出集验收；发布要求至少 8 个留出任务、重复 2 次、bootstrap 95% 区间下界大于 0、符号检验通过，成本涨幅不超过 25%，还要做消融归因。最后人工复核哈希才能发布，随时能回滚。

### 17.11 前端：Electron + 事件驱动刷新

**备选**：Tauri、纯浏览器页面、轮询刷新。

**选择**：Electron + React + Vite + TanStack Query；`assistant_delta` / `reasoning_delta` 只更新本地状态（`liveState` 归并），持久事件按事件类型失效对应查询；`conversation.send` / `run.recover` 超时 30 分钟，其余 30 秒。

**理由**：
- 流式 token 每个都回查数据库会让界面追不上输出，因此 token 走本地 reducer，只有 `tool_result`、`approval_*`、`agent_completed` 等持久事件才失效查询。
- `conversation.send` 阻塞到 Run 结束（可能等审批数分钟），长超时只给这两个方法。
- 独立置顶审批窗口（`#approval`）只在 `ui_scope=desktop` 或 `computer_*` 时打开，避免主窗口被遮住。
- Electron 直接读写本地文件与进程，与 Host 同机同用户，不需要额外鉴权层。

**代价**：安装包体积较大；桌面端构建依赖 Node 20。

> **面试中怎么讲**：前端刷新是事件驱动的：流式 token 只更新本地状态，不查库，否则界面追不上输出；只有持久事件，比如工具结果、审批、运行结束，才去失效对应查询。长任务那个 send 调用我单独给了 30 分钟超时，因为可能一直等着审批。

### 17.12 备选方案速查

| 问题 | 备选 | 选择 | 放弃原因 |
|---|---|---|---|
| 向量检索 | Milvus / Qdrant / pgvector | SQLite FTS5 + 可选向量 + RRF | 数据量小、要零运维、要同库事务 |
| 数据库 | PostgreSQL / MySQL | SQLite | 单用户本机、单文件、可备份 |
| 通信 | REST / gRPC | WebSocket + JSON-RPC 2.0 | 一条连接同时做请求响应与推送 |
| 后端框架 | 裸 HttpServer / Servlet | Spring Boot 3.5 | 原生 WebSocket、配置绑定与测试基建 |
| 并发 | 虚拟线程 / 多进程 | 平台线程池 + CompletableFuture | IO 等待为主、阻塞等待审批直接 |
| 模型接入 | SDK / LangChain | 三协议自实现 | 网关差异与用量归一化需要掌控请求体 |
| 工具暴露 | 全量声明 | 核心常驻 + `tool_catalog` 激活 | 省上下文、减少选错 |
| 上下文压缩 | 只截断 / 只丢历史 | 四道闸门 | 损失可控、超限报错 |
| 审批 | 工具名白名单 | HMAC 绑定完整参数 | 改一个字符即需重新审批 |
| 沙箱 | 容器 / bubblewrap | macOS Seatbelt、非 macOS 拒绝 | 不降级裸跑 |
| 自动化去重 | 内存 / 时间窗 | `BEGIN IMMEDIATE` + 唯一键 | 重启不丢、边界精确 |
| 知识写入 | 自动入库 | 候选制 + 5 项人工检查 | 防注入与误用 |
| RSI 发布 | 均值比较 | 统计检验 + 人工复核 | 防偶然胜出与退化 |

### 17.13 开发过程中的经验

- **契约先行**：先冻结 70 个 RPC、SQLite schema v6、环境变量与错误码，再实现功能；两端按同一契约写测试，改一个方法名会同时失败。
- **复现优先于猜测**：每个问题先写最小复现（直接调 RPC 或写一个测试），确认根因再改代码。例如 `conversation.delete` 的引用断裂、取消运行后残留 pending 审批，都是先复现才确认的。
- **测试要测行为而不是时序**：依赖调度顺序的测试在全量运行时会偶发失败；把「等任务取消」改成直接调用 `run_cancel` 后稳定。
- **错误映射要统一**：非法 cron、非数字 `limit` 之前会冒成 `-32603 Internal error`；统一转成 `-32602` 或回退默认值，并给两版补了同样的用例。
- **网关兼容性靠实测**：空工具输出必须是 `""` 而不是 `null`；`stream_options.include_usage` 只有 DashScope 省略；这类细节只有对真实网关跑过才会暴露。
- **并发要显式建模**：SQLite 需要 `busy_timeout`；自动化认领需要 `BEGIN IMMEDIATE` 与去重键；WebSocket 重连时要防止旧连接的 `onclose` 覆盖新连接状态。
- **引用完整性**：删除会话保留审计记录，但断开 `runs.conversation_id`、清理会话级权限规则与摘要键，避免孤儿数据在后续恢复或校验时报错。
- **文档与测试同步**：改动用例数、测试地图、环境变量表在提交时一起更新，避免文档与代码漂移。

---

> **面试中怎么讲**：总结成一句：每个选型我都知道备选是什么、为什么没选、代价在哪。比如 SQLite 的单写者、非 macOS 没有同等沙箱，我都认，也写进了文档——面试官追问边界时，能答出代价比只讲优点更可信。

## 十八、项目面经

> 以下问答基于本仓库代码与实测结果整理。

**Q1：这个项目和「框架」有什么区别？**
A：框架提供抽象 DSL，很多关键可靠性逻辑被黑盒封装；本项目提供的是模型之外的一套机制——核心是长任务可靠性（检查点、预算、审批、沙箱、上下文压缩）与知识治理（候选审核、RSI），所有环节可控、可测、可审计。

**Q2：为什么不用 LangChain 之类？**
A：需要精确控制工具可见性、审批、上下文预算、恢复与审计；自研可以把关键行为写成测试可验证的不变量，并避免依赖演进的框架黑盒。

**Q3：为什么用 Spring Boot 而不是更轻量的 HttpServer？**
A：需要 WebSocket、静态资源托管、JSON 绑定、配置绑定与测试基建；Spring Boot 3.5 + Java 17 可在服务器 Docker 中直接构建，且对 `WebSocketHandler` 的支持足够直接（`Hub` 自实现 JSON-RPC 分发，不引入 STOMP）。

**Q4：Java 没有协程，如何保证长任务并发与取消？**
A：每个 Run 提交到线程池并返回 `CompletableFuture`；`run.cancel/interrupt` 通过 `future.cancel(true)` 协作取消并落库状态；审批等待用 `CompletableFuture.get()` 阻塞运行线程（带超时轮询取消标志），由 `approval.approve/deny` 完成；`close()` 时先中断自动化线程、再取消后台任务并等待线程池终止。JDK 17 下用平台线程池已足够承载单机几十个并行 Run。

**Q5：长任务常见的失败模式与防护措施？**
A：四类失败——上下文膨胀、重复循环、预算失控、崩溃中断。对应：分层压缩 + 每步预算检查；重复调用/停滞守卫 + 三级预算 + max_steps；检查点与恢复；审批 + 沙箱 + 白名单 + Prompt Injection 审核。每项都有对应测试。

**Q6：检查点保存哪些内容？恢复后会不会重复执行？**
A：保存模型消息、用量、下一步序号、任务 ID、激活工具、模型调用次数。恢复克隆状态创建新 Run，从下一步继续，不重放已完成工具；MCP 失败不重发并标记不确定。

**Q7：上下文超出预算时的处理流程？**
A：先截断长工具结果（首尾保留）；仍超就保留近期片段、对旧前缀摘要并持久化；再不够就按用户轮次丢弃最早消息；仍超 max_input 则报错，防止静默超窗。工具调用与结果不拆散。

**Q8：为什么工具按需激活而不是全部提供给模型？**
A：工具声明占用上下文与选择成本；核心工具常驻，其余通过 `tool_catalog` 按能力检索激活（每次最多 8 个），避免一次性暴露几十个工具；恢复时能从检查点恢复已激活集合。

**Q9：审批与沙箱如何配合？**
A：审批决定是否允许某次操作（含作用域与完整参数 HMAC 绑定），沙箱限定操作能触达的范围（路径、环境变量、Seatbelt）。沙箱不可用时直接拒绝，不降级。

**Q10：如何防止 Agent 被 Prompt Injection 影响？**
A：外部内容视为数据；自动扫描只预标记；记忆/Wiki/Skill 必须人工审核 5 项；来源必须可验证；隔离即不进入上下文；评测模式禁用网络/搜索类工具。

**Q11：Skill 自进化如何避免效果退化？**
A：只允许单点编辑（锚点唯一）；dev 集上 A/B；在冻结后再测回归集和留出集；发布门槛包括 ≥8 个留出任务、重复 ≥2、bootstrap 95% 区间下界 >0、符号检验、token/调用增幅上限、家族不退化和不劣于无 Skill；再做消融与 Shapley 归因；人工复核加 winner 哈希一致性；可回滚。留出样本此前暴露过会拒绝使用。

**Q12：自动化如何保证不重复触发？**
A：认领 occurrence 在单个 `BEGIN IMMEDIATE` 事务中检查 `automation_occurrences` 唯一键和未完成同源 Run，再创建 Run 并更新下次时间；重启时 running 标 interrupted、仅 pending 恢复一次。

**Q13：记忆超过容量上限时的处理方式？**
A：active 上限 50；维护模型从按保留分数排序的候选里选择归档/延后，最多归档超出数量；无模型时记录 deferred 不擅自处理；归档可恢复。

**Q14：评测模式有什么特殊处理？**
A：`OVI_AGENT_BENCHMARK_CONTAINER` 只在 worker 进程中生效；工具锁定为 `read_file/list_files/write_file/shell` 四个本地仓库工具，禁止搜索等工具，防止从外部获取答案；每题一次性 Docker 容器并挂载只读后端目录。

**Q15：前后端的通信方式？**
A：WebSocket 上 JSON-RPC 2.0；前端 `rpc.ts` 维护请求 ID 与 pending、超时（长任务 30 分钟）、重连后拒绝旧请求；Host 通过 Hub 广播事件，前端按事件类型失效 React Query 缓存；流式 token 走 `assistant_delta`/`reasoning_delta`。

**Q16：工具成功但输出为空时会遇到什么问题？**
A：`tool` 消息的 `content` 不能是 JSON `null`——部分 OpenAI 兼容网关（如 LiteLLM）会返回 400「Missing required parameter: 'messages'」。所以空输出要发空字符串 `""`（回归测试 `emptyToolOutputIsSentAsEmptyStringNotJsonNull`）。

**Q17：如何保证 SQLite 数据的兼容与可迁移？**
A：schema 与触发器一次性建好（含 FTS5 trigram 与触发器），时间戳统一 `yyyy-MM-dd'T'HH:mm:ss.SSS'Z'`，JSON 字段全部 snake_case，`user_version=6` 记录版本；升级前用 `VACUUM INTO` 在数据库同目录生成一致性快照；每次操作独立连接 + WAL + `busy_timeout=15000`，显式 `BEGIN IMMEDIATE` 处理跨线程写入竞争（测试 `DatabaseTest` 验证 schema、FTS 与升级备份）。

**Q18：实现中容易出错的细节？**
A：① 持久规则 HMAC 与 RSI 指纹都依赖「键排序 + 固定 `", "` / `": "` 分隔」的规范化 JSON，Java 侧专门实现了 `SkillTrials.canonicalJson` 并写出测试 `fingerprintMatchesCanonicalJson` 固定结果；② 中文分词与正则：`\w` 在 Java 里不含汉字，`MemorySearch` 用 `[\w\u4e00-\u9fff]+`；③ sqlite-jdbc 的 `setAutoCommit(false)` 会隐式开事务导致 `BEGIN IMMEDIATE` 报错，改为 `autoCommit=true` + 显式 SQL 事务边界，并调整 `busy_timeout`；④ 超时与取消需要映射为 `InterruptedException` / `RpcFault`，并在各层检查中断标志，避免线程泄漏。

**Q19：如何验证「行为不变量」？**
A：67 个 JUnit 用例逐条覆盖：预算三级（`CoreRuntimeTest.runBudgetWarnsFinalizesAndStops`）、压缩闸门（`contextCompactsOldRoundsAndPersistsSummary`、`stepContextCompactsGrowingToolHistory`）、审批 HMAC（`permissionRules*` 三个用例）、沙箱越界（`sandboxConfinesPathsAndEnvironment`）、检查点恢复（`checkpointCanBeClonedForRecovery`、`recoveredRunBudgetIncludesInheritedUsageWithoutDoubleCounting`）、自动化幂等（`ApplicationTest.automationLifecycle` 等）、候选审核（`memory*`、`wiki*`、`skillLearningNeverAutoPromotes`）、RSI 门槛（`SkillAnalysisTest`、`SkillRsiTest`）、Web 静态资源与 Origin 校验（`WebBundleTest`）。

**Q20：这个项目有哪些可扩展点？**
A：新增工具或 MCP；新增记忆/Wiki 来源类型；扩展 RSI 执行引擎（fixture/runtime/docker）；新增模型协议；扩展审批策略与作用域；扩展桌面端视图；后续可加多 Agent 编排与任务图。

## 附录：架构图索引

所有图均为程序化生成的 SVG（`docs/diagrams/build_diagrams.py`），风格为「彩色分层容器 + 白色卡片 + 少量箭头」。共 30 张。

### 系统导览图（6 张）

| 图 | 内容 | 文档位置 |
|---|---|---|
| `beginner-map.svg` | 一次请求的生命周期、两个进程与 8 个核心名词 | 1.2 |
| `beginner-start.svg` | 启动三步走、配置优先级、8 个环境变量 | 5.2 |
| `beginner-flow.svg` | 首次对话：前端/Host 双侧流程、返回字段、三种协议 | 7.1、八.1 |
| `beginner-tables.svg` | SQLite 21 张表分组 | 6.1 |
| `beginner-rpc.svg` | 70 个 RPC 方法 12 组 | 6.2 |
| `beginner-tests.svg` | 67 个 JUnit 用例分布 | 16.3 |

### 模块架构图（24 张）

| 图 | 内容 | 文档位置 |
|---|---|---|
| `architecture-overview.svg` | 整体分层架构 | 一.1 |
| `run-loop.svg` | Run 主循环 | 4.1、七.2 |
| `compression-pipeline.svg` | 压缩四道闸门与阈值 | 九.4 |
| `context-governance.svg` | 上下文治理与分层记忆 | 九.4 |
| `approval-flow.svg` | 审批门 | 八.6 |
| `post-run.svg` | 运行后处理 | 八.12 |
| `security-layers.svg` | 安全纵深 | 十三.2 |
| `rsi-engines.svg` | RSI 三档试跑引擎 | 十四.3 |
| `memory-system.svg` | 四层记忆与候选生命周期 | 九.6 |
| `memory-storage.svg` | Markdown / SQLite 双存储 | 九.6 |
| `run-state.svg` | 状态机、检查点与恢复 | 十二.1 |
| `plan-mode.svg` | 计划模式与两道关口 | 十一.3 |
| `automation-flow.svg` | 调度循环与重启恢复 | 十五.1 |
| `mcp-flow.svg` | MCP 进程、命名权限、故障边界 | 十四.1 |
| `computer-flow.svg` | 观察-行动循环与停滞守卫 | 4.4 |
| `observability.svg` | 事件流、Trace 与证据 | 7.7 |
| `task-state.svg` | Task Spec 版本与绑定 | 十.3 |
| `desktop-ui.svg` | 桌面端八视图与事件刷新 | 十五.2 |
| `rpc-protocol.svg` | WebSocket + JSON-RPC 生命周期 | 十五.2 |
| `model-client.svg` | 三种协议、角色模型、流式用量 | 八.3 |
| `tool-catalog.svg` | tool_catalog 激活流程 | 八.4 |
| `tool-governance.svg` | 三层工具、检查顺序、双层边界 | 十三.1 |
| `skill-rsi.svg` | Skill 自进化 RSI 闭环 | 十四.3 |
| `deployment.svg` | 部署形态与基准容器 | 十五.2 |

---

*本文档基于 Ovi-Agent 当前仓库实现整理，所有名称、变量、路径均使用项目现名（Ovi-Agent / OVI_AGENT_* / backend-java / ovi-agent-java）。*
