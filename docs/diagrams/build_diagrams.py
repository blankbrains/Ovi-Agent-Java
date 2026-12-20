"""Generate rounded, layered card-style architecture diagrams (SVG) for the Ovi-Agent guide.

Visual language (soft / rounded):
  - large soft-gradient containers with very rounded corners (rx 24), faint coloured border and shadow
  - header: coloured rounded-square badge (number) + bold title + grey subtitle
  - white cards with rounded corners (rx 14), subtle shadow, coloured left pill-bar,
    bold title and muted description
  - thin soft connectors: double-headed arrows between peer containers, gentle down arrows between layers
"""
from __future__ import annotations

import html
import sys
from pathlib import Path

OUT = Path(__file__).resolve().parent
FONT = "'Segoe UI', 'Microsoft YaHei', 'PingFang SC', 'Noto Sans CJK SC', sans-serif"

# fill_top, fill_bottom, border, accent, pill_tint, soft_shadow
PALETTE = {
    "blue":   ("#F7FBFF", "#EAF3FF", "#C4DBFB", "#2563EB", "#E7F0FE", "#DCE9FD"),
    "teal":   ("#F4FDF9", "#E6F8F0", "#B4E5D0", "#0E9F6E", "#E0F5EC", "#D3F0E3"),
    "purple": ("#FAF8FF", "#F1EBFF", "#D5C8F8", "#6D4AE0", "#ECE5FE", "#E4D9FC"),
    "amber":  ("#FFFBF3", "#FEF2DF", "#F5D9AE", "#C97A0A", "#FDF0DC", "#FBE5C6"),
    "cyan":   ("#F3FBFE", "#E6F6FC", "#B4DFEE", "#0B8DB3", "#E0F4FA", "#D2EDF6"),
    "rose":   ("#FFF6F6", "#FEEAEC", "#F5C4C8", "#D64550", "#FCE7E9", "#FAD9DC"),
    "slate":  ("#F8FAFC", "#EFF3F8", "#D6DEE9", "#475569", "#EDF1F6", "#E3E9F1"),
}

# content top offset inside a container (header occupies ~58px)
TOP = 58

_uid = 0


def next_id(prefix: str) -> str:
    global _uid
    _uid += 1
    return f"{prefix}{_uid}"


def esc(text: str) -> str:
    return html.escape(str(text), quote=True)


def text_width(text: str, size: float) -> float:
    width = 0.0
    for ch in text:
        if ord(ch) > 0x2E80:
            width += size
        elif ch in "il.,:;'| ":
            width += size * 0.32
        elif ch.isupper():
            width += size * 0.66
        else:
            width += size * 0.56
    return width


def wrap(text: str, size: float, max_width: float) -> list[str]:
    lines: list[str] = []
    for raw in str(text).split("\n"):
        if not raw:
            lines.append("")
            continue
        line = ""
        for ch in raw:
            if text_width(line + ch, size) > max_width and line:
                lines.append(line)
                line = ch
            else:
                line += ch
        lines.append(line)
    return lines


def defs() -> str:
    return (
        "<defs>\n"
        "  <filter id=\"shadowCard\" x=\"-20%\" y=\"-30%\" width=\"140%\" height=\"170%\">\n"
        "    <feDropShadow dx=\"0\" dy=\"2\" stdDeviation=\"2.4\" flood-color=\"#0F172A\" flood-opacity=\"0.10\"/>\n"
        "  </filter>\n"
        "  <filter id=\"shadowBox\" x=\"-6%\" y=\"-8%\" width=\"112%\" height=\"122%\">\n"
        "    <feDropShadow dx=\"0\" dy=\"4\" stdDeviation=\"6\" flood-color=\"#0F172A\" flood-opacity=\"0.08\"/>\n"
        "  </filter>\n"
        "  <marker id=\"arrowHead\" viewBox=\"0 0 10 10\" refX=\"8\" refY=\"5\" markerWidth=\"7\" markerHeight=\"7\" orient=\"auto-start-reverse\">\n"
        "    <path d=\"M 1 1.5 L 8.5 5 L 1 8.5 Z\" fill=\"#8FA3BF\"/>\n"
        "  </marker>\n"
        "  <marker id=\"arrowHeadSoft\" viewBox=\"0 0 10 10\" refX=\"8\" refY=\"5\" markerWidth=\"6\" markerHeight=\"6\" orient=\"auto-start-reverse\">\n"
        "    <path d=\"M 1 1.5 L 8.5 5 L 1 8.5 Z\" fill=\"#B6C4D8\"/>\n"
        "  </marker>\n"
        "</defs>"
    )


def ellipsis(text: str, size: float, max_width: float) -> str:
    """Truncate a single line with an ellipsis so it never overflows its card."""
    if text_width(text, size) <= max_width:
        return text
    out = ""
    for ch in text:
        if text_width(out + ch, size) > max_width - size:
            break
        out += ch
    return out.rstrip() + "…"


def card(x: float, y: float, w: float, h: float, title: str, sub: str, colour: str,
         title_size: float = 14.5, sub_size: float = 11.5, *, shadow: bool = True) -> str:
    _, _, border, accent, tint, _ = PALETTE[colour]
    parts = [
        f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="14" fill="#FFFFFF" stroke="#E6ECF5" stroke-width="1.2"'
        + (' filter="url(#shadowCard)"' if shadow else '') + '/>',
        f'<rect x="{x + 9}" y="{y + 11}" width="4.5" height="{max(10, h - 22)}" rx="2.25" fill="{accent}"/>',
    ]
    tx = x + 23
    avail = w - 36

    # Compact rows (h < 48): single baseline, bold title on the left, muted text right-aligned.
    if h < 48:
        base = y + h / 2 + title_size * 0.36
        t = ellipsis(title, title_size, avail)
        parts.append(
            f'<text x="{tx}" y="{base:.1f}" font-size="{title_size}" font-weight="700" fill="#1F2937">{esc(t)}</text>'
        )
        if sub:
            title_w = text_width(t, title_size)
            sub_avail = avail - title_w - 14
            if sub_avail > 60:
                s = ellipsis(sub.replace("\n", " · "), sub_size, sub_avail)
                parts.append(
                    f'<text x="{x + w - 13}" y="{base:.1f}" font-size="{sub_size}" fill="#64748B" text-anchor="end">{esc(s)}</text>'
                )
        return "\n".join(parts)

    tl = wrap(title, title_size, avail)
    if len(tl) > 2:
        tl = tl[:2]
        tl[-1] = ellipsis(tl[-1], title_size, avail)
    ty = y + 23
    for i, line in enumerate(tl):
        parts.append(
            f'<text x="{tx}" y="{ty + i * (title_size + 3)}" font-size="{title_size}" font-weight="700" fill="#1F2937">{esc(line)}</text>'
        )
    if sub:
        sy = ty + len(tl) * (title_size + 3) + 1
        # only keep as many lines as fit inside the card
        max_lines = max(1, int((y + h - 8 - sy) // (sub_size + 4)) + 1)
        sl = wrap(sub, sub_size, avail)
        if len(sl) > max_lines:
            sl = sl[:max_lines]
            sl[-1] = ellipsis(sl[-1], sub_size, avail)
        for i, line in enumerate(sl):
            parts.append(
                f'<text x="{tx}" y="{sy + i * (sub_size + 4)}" font-size="{sub_size}" fill="#64748B">{esc(line)}</text>'
            )
    return "\n".join(parts)


def container(x: float, y: float, w: float, h: float, num: str, title: str, colour: str,
              *, subtitle: str | None = None, radius: int = 24) -> str:
    fill_top, fill_bot, border, accent, _, _ = PALETTE[colour]
    gid = next_id("g")
    parts = [
        f'<linearGradient id="{gid}" x1="0" y1="0" x2="0.6" y2="1">'
        f'<stop offset="0" stop-color="{fill_top}"/><stop offset="1" stop-color="{fill_bot}"/></linearGradient>',
        f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{radius}" fill="url(#{gid})" stroke="{border}" stroke-width="1.6" filter="url(#shadowBox)"/>',
        f'<rect x="{x + 16}" y="{y + 14}" width="26" height="26" rx="9" fill="{accent}"/>',
        f'<text x="{x + 29}" y="{y + 31.5}" font-size="11.5" font-weight="700" fill="#FFFFFF" text-anchor="middle">{esc(num)}</text>',
        f'<text x="{x + 50}" y="{y + 30}" font-size="14.5" font-weight="700" fill="{accent}">{esc(title)}</text>',
    ]
    if subtitle:
        parts.append(f'<text x="{x + 50}" y="{y + 46}" font-size="11.5" fill="#7C8BA1">{esc(subtitle)}</text>')
    return "\n".join(parts)


def arrow_down(x: float, y1: float, y2: float, colour: str = "#8FA3BF") -> str:
    marker = "arrowHead" if colour == "#8FA3BF" else "arrowHeadSoft"
    return (
        f'<line x1="{x}" y1="{y1}" x2="{x}" y2="{y2 - 4}" stroke="{colour}" stroke-width="1.8" marker-end="url(#{marker})"/>'
    )


def arrow_right(x1: float, x2: float, y: float, colour: str = "#8FA3BF", *, both: bool = False) -> str:
    marker = "arrowHead" if colour == "#8FA3BF" else "arrowHeadSoft"
    start = f' marker-start="url(#{marker})"' if both else ""
    return (
        f'<line x1="{x1}" y1="{y}" x2="{x2 - 4}" y2="{y}" stroke="{colour}" stroke-width="1.8"{start} marker-end="url(#{marker})"/>'
    )


def legend(x: float, y: float, items: list[tuple[str, str]] | None = None) -> str:
    items = items or [
        ("#2563EB", "桌面端 / 接入"), ("#0E9F6E", "Host 编排"), ("#6D4AE0", "执行内核"),
        ("#C97A0A", "Harness 治理"), ("#0B8DB3", "存储与状态"), ("#D64550", "外部与评测"),
    ]
    out, cx = [], x
    for colour, label in items:
        out.append(f'<circle cx="{cx + 5}" cy="{y}" r="5" fill="{colour}"/>')
        out.append(f'<text x="{cx + 15}" y="{y + 4}" font-size="12" fill="#5B6B82">{esc(label)}</text>')
        cx += 30 + text_width(label, 12)
    return "\n".join(out)


def note_line(x: float, y: float, text: str, *, anchor: str = "middle", size: float = 12.5,
              colour: str = "#64748B", weight: str = "400") -> str:
    return f'<text x="{x}" y="{y}" font-size="{size}" fill="{colour}" text-anchor="{anchor}" font-weight="{weight}">{esc(text)}</text>'


def header(width: int, caption: str = "") -> list[str]:
    out = [legend(28, 30)]
    if caption:
        out.append(f'<text x="{width - 28}" y="30" font-size="12" fill="#94A3B8" text-anchor="end">{esc(caption)}</text>')
    return out


def svg_doc(width: int, height: int, body: list[str]) -> str:
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" width="{width}" height="{height}" viewBox="0 0 {width} {height}" '
        f'font-family="{FONT}">\n'
        + defs() + "\n"
        + f'<rect width="{width}" height="{height}" fill="#FFFFFF"/>\n'
        + "\n".join(body)
        + "\n</svg>\n"
    )


def rows(y: float, count: int, h: float, gap: float) -> list[float]:
    return [y + i * (h + gap) for i in range(count)]


def block_h(count: int, h: float, gap: float) -> float:
    return TOP + count * h + (count - 1) * gap + 16


# ============================================================== 01 overall ====
def build_overview() -> str:
    W, H = 1520, 1080
    b: list[str] = header(W, "Ovi-Agent · 整体架构")
    cw = (1444 - 3 * 18) / 4

    y1 = 56
    h1 = block_h(1, 68, 0)          # 142
    b.append(container(28, y1, 1444, h1, "01", "桌面端 · Electron + React", "blue",
                       subtitle="工作台：对话 / 运行 Trace / 记忆治理 / 审批 / 自动化 / 交付物"))
    cards = [
        ("💬 对话工作台", "流式回答 · 计划确认 · 多会话"),
        ("📊 运行 Trace", "事件回放 · 用量 · 预算轨迹"),
        ("🧠 记忆与知识治理", "候选审核 · Wiki · Skill 实验"),
        ("🔐 审批 / 自动化 / 交付物", "独立置顶审批窗 · 电脑操作"),
    ]
    for i, (t, s) in enumerate(cards):
        b.append(card(48 + i * (cw + 18), y1 + TOP, cw, 68, t, s, "blue"))
    y2 = y1 + h1 + 28
    b.append(arrow_down(750, y1 + h1, y2))

    h2 = block_h(1, 66, 0)
    b.append(container(28, y2, 1444, h2, "02", "Java Host · Spring Boot · 127.0.0.1:8765", "teal",
                       subtitle="JSON-RPC 2.0 Hub：请求 / 响应 + 服务端事件广播"))
    host = [
        ("server · Hub", "HTTP 端点 · WS /rpc · 生命周期"),
        ("Application", "70 RPC · executeRun · 审批编排"),
        ("事件与广播", "agent.event · approval.* · artifact.created"),
        ("本地边界", "仅 loopback · 可信 Host 校验 · 下载鉴权"),
    ]
    for i, (t, s) in enumerate(host):
        b.append(card(48 + i * (cw + 18), y2 + TOP, cw, 66, t, s, "teal"))
    y3 = y2 + h2 + 28
    b.append(arrow_down(750, y2 + h2, y3))

    rows5 = rows(y3 + TOP, 5, 46, 8)
    h3 = block_h(5, 46, 8)
    b.append(container(28, y3, 700, h3, "03", "执行内核 · Agent Runtime", "purple",
                       subtitle="模型提议，Host 决策；每一轮固定顺序"))
    b.append(container(756, y3, 716, h3, "04", "Harness 治理层 · 可插拔策略", "amber",
                       subtitle="审批 / 沙箱 / 检查点 / 证据 / MCP / 电脑"))
    left = [
        ("agent · ModelClient", "OpenAI Chat / Responses · Anthropic Messages · 流式"),
        ("ToolExecutor", "可见性 · plan 白名单 · 审批 · 沙箱路径"),
        ("core · ContextManager", "token 估算 · 工具结果压缩 · 滚动摘要"),
        ("core · RuntimePolicy", "三级预算 80k/100k/120k · 重复调用守卫"),
        ("core · ComputerGuard", "连续 3 次失败 / 画面不变 → 停滞守卫"),
    ]
    for i, (t, s) in enumerate(left):
        b.append(card(48, rows5[i], 660, 46, t, s, "purple", 13.5, 10.8))
    right = [
        ("core · PermissionRules", "run > conversation > global · HMAC 参数绑定"),
        ("core · Sandbox", "Seatbelt · 环境白名单 · 拒绝降级"),
        ("core · CheckpointStore", "模型输入边界 · 步骤边界 · 恢复克隆"),
        ("core · EvidenceStore", "工具结果原文 · content_sha256"),
        ("agent · McpManager", "stdio 子进程 · 单 in-flight · 失败不重发"),
    ]
    for i, (t, s) in enumerate(right):
        b.append(card(776, rows5[i], 676, 46, t, s, "amber", 13.5, 10.8))
    y4 = y3 + h3 + 28
    b.append(arrow_down(378, y3 + h3, y4))
    b.append(arrow_down(1114, y3 + h3, y4))

    rows4 = rows(y4 + TOP, 4, 40, 6)
    h4 = block_h(4, 40, 6)
    b.append(container(28, y4, 700, h4, "05", "状态与存储", "cyan",
                       subtitle="SQLite WAL 为运行事实 · Markdown 为记忆持久源"))
    store = [
        ("SQLite WAL", "会话 · Run · 事件 · 检查点 · 证据 · 权限规则"),
        ("Markdown 持久化", "memory/*.md · CORE.md · 可重建 SQLite 投影"),
        ("数据目录", "artifacts · screenshots · skills · settings"),
        ("kv / 迁移", "schema v6 · 升级前自动备份"),
    ]
    for i, (t, s) in enumerate(store):
        b.append(card(48, rows4[i], 660, 40, t, s, "cyan", 13, 10.5))
    b.append(container(756, y4, 716, h4, "06", "模型与外部资源", "rose",
                       subtitle="模型 API · MCP Servers · RSI 容器 · macOS Helper"))
    ext = [
        ("模型 API", "OpenAI · DeepSeek · Qwen · Anthropic"),
        ("MCP Servers", "权限 allowed / human_approval / forbidden"),
        ("RSI 评测容器", "Docker 一次性容器 · 无网络只读"),
        ("macOS Computer Helper", "Swift stdio JSON · 文件锁租约"),
    ]
    for i, (t, s) in enumerate(ext):
        b.append(card(776, rows4[i], 676, 40, t, s, "rose", 13, 10.5))

    ny = y4 + h4 + 34
    b.append(note_line(760, ny, "数据目录默认 backend-java/.ovi-agent-java ｜ 工作区默认 backend-java/workspace ｜ 前端通过 WebSocket /rpc 与 Host 通信"))
    b.append(note_line(760, ny + 26, "长任务主线：Run 可中断可恢复 · 预算三级防失控 · 知识先候选后审核 · Skill 经验经 RSI 评估才发布", colour="#94A3B8", size=12))
    return svg_doc(W, H, b)


# ============================================================== 02 run loop ====
def build_run_loop() -> str:
    W, H = 1520, 690
    b: list[str] = header(W, "一次普通 Coding Run 的执行闭环")

    steps = [
        ("① 接收消息", "conversation.send\n写入用户消息\n创建 Run(pending)", "blue"),
        ("② 预算检查", "token / 模型调用\nwarning → finalizing\n→ exceeded 终止", "amber"),
        ("③ 准备上下文", "ContextManager\nprepare_step\n组装 + 分层压缩", "purple"),
        ("④ 保存检查点", "模型输入边界\nmodel_messages\nusage / next_step", "cyan"),
        ("⑤ 模型调用", "ModelClient\n流式文本 / 推理\n/tool_calls", "purple"),
    ]
    cw, gap = 268, 24
    r1, r2 = 62, 252
    for i, (t, s, col) in enumerate(steps):
        x = 28 + i * (cw + gap)
        b.append(card(x, r1, cw, 128, t, s, col, 14.5, 11.5))
        if i < len(steps) - 1:
            b.append(arrow_right(x + cw, x + cw + gap, r1 + 64))

    steps2 = [
        ("⑥ 工具执行", "ToolExecutor\n审批 · 沙箱 · 顺序执行\n→ 证据", "blue"),
        ("⑦ 记录与检查点", "tool 消息 · 事件\n步骤后检查点\n→ 下一步", "cyan"),
        ("⑧ 完成", "无 tool_calls\nRun=completed\n广播 agent_completed", "teal"),
        ("⑨ 后处理 post_run", "记忆反思 · 容量维护\nSkill 学习 · RSI 触发", "amber"),
    ]
    for i, (t, s, col) in enumerate(steps2):
        x = 28 + i * (cw + gap)
        b.append(card(x, r2, cw, 128, t, s, col, 14.5, 11.5))
        if i < len(steps2) - 1:
            b.append(arrow_right(x + cw, x + cw + gap, r2 + 64))

    # dashed U-loop from ⑦ bottom back to ② bottom (they are vertically aligned)
    x_loop = 28 + 1 * (cw + gap) + cw / 2
    b.append(
        f'<path d="M {x_loop + 20} {r2 + 128} L {x_loop + 20} {r2 + 150} Q {x_loop + 20} {r2 + 160} {x_loop + 10} {r2 + 160} '
        f'L {x_loop - 10} {r2 + 160} Q {x_loop - 20} {r2 + 160} {x_loop - 20} {r2 + 150} L {x_loop - 20} {r1 + 134}" '
        f'fill="none" stroke="#B6C4D8" stroke-width="1.8" stroke-dasharray="6 5" marker-end="url(#arrowHeadSoft)"/>'
    )
    b.append(note_line(760, 430, "循环：每轮 预算检查 → 上下文 → 检查点 → 模型 → 工具 → 检查点（最多 max_steps=12）",
                       colour="#64748B", size=12.5))

    gy = 466
    b.append(container(28, gy, 1444, block_h(1, 82, 0), "G", "循环与预算约束（防失控）", "amber",
                       subtitle="三重防线 + 恢复入口：任何一条触发都写入事件与 stop_reason"))
    guards = [
        ("三级预算", "warning 80k/16 次\nfinalizing 100k/20 次\nhard 120k/24 次"),
        ("强制收尾", "finalizing 清空工具声明\n追加 final_instruction\n禁止再调工具"),
        ("重复调用守卫", "连续 3 轮相同\n工具名 + 参数签名\n→ repeated_tool_call"),
        ("步数上限", "max_steps 默认 12\n超限 → stop_reason\n=max_steps"),
        ("中断与恢复", "run.interrupt → interrupted\nrun.recover 克隆检查点\n继续并继承用量"),
    ]
    gw = (1444 - 40 - 4 * 14) / 5
    for i, (t, s) in enumerate(guards):
        b.append(card(48 + i * (gw + 14), gy + TOP, gw, 82, t, s, "amber", 13.5, 10.8))
    return svg_doc(W, H, b)


# ============================================================== 03 context ====
def build_context() -> str:
    W, H = 1520, 800
    b: list[str] = header(W, "上下文治理 · 每步预算与分层压缩")

    ya = 56
    rows_a = rows(ya + TOP, 5, 38, 10)
    ha = block_h(5, 38, 10)
    b.append(container(28, ya, 520, ha, "A", "系统提示层 · 固定顺序拼接", "purple",
                       subtitle="prepare_step 每步重建，不写回原始历史"))
    parts = [
        ("基础系统指令", "含模式指令（normal / plan）"),
        ("核心记忆 CORE.md", "稳定事实与偏好"),
        ("长期记忆索引", "最多 5 条已审核摘要线索"),
        ("Wiki 索引 · 任务状态", "已审核项目知识 · 活动 Task Spec"),
        ("Skill 目录 · 滚动摘要", "启用 Skill 摘要 · Run context summary"),
    ]
    for i, (t, s) in enumerate(parts):
        b.append(card(48, rows_a[i], 480, 38, t, s, "purple", 13.2, 10.6))

    rows_b = rows(ya + TOP, 4, 52, 10)
    hb = block_h(4, 52, 10)
    b.append(container(572, ya, 900, hb, "B", "历史消息 · 每步重新裁剪（分层压缩）", "blue",
                       subtitle="阶段标记 compaction_stage：none → tool_results → step_summary"))
    hist = [
        ("① 工具结果截断", "超限只保留首尾，插入 [tool output compacted: N characters]"),
        ("② 滚动摘要旧前缀", "保留近期约 working/2，摘要写 kv，校验非空/≤24k/有词项重叠"),
        ("③ 按用户轮次丢弃最早消息", "不拆散 assistant tool_call 与对应 tool 消息"),
        ("④ 校验 ≤ max_input", "仍超限抛错，防止静默超窗"),
    ]
    for i, (t, s) in enumerate(hist):
        b.append(card(592, rows_b[i], 860, 52, t, s, "blue", 13.2, 10.6))

    yc = max(ya + ha, ya + hb) + 28
    b.append(arrow_down(760, max(ya + ha, ya + hb), yc))
    b.append(container(28, yc, 1444, block_h(1, 74, 0), "C", "输入预算计算 · 每步独立计算", "teal",
                       subtitle="max_input → working_input → 工具结果预算"))
    budget = [
        ("上下文窗口", "qwen 131072 · claude 200000\ngpt 128000 · deepseek 64000"),
        ("max_input", "max(8192, min(window-8192,\nwindow*0.78))"),
        ("working_input", "max(4096, max_input*0.86)\n再扣工具声明 token"),
        ("工具结果预算", "working 的 25%\n（下限 2048）"),
        ("Token 估算", "ASCII/4 + 非 ASCII + 4\n消息 +6 · tool_calls 计入"),
    ]
    bw = (1444 - 40 - 4 * 14) / 5
    for i, (t, s) in enumerate(budget):
        b.append(card(48 + i * (bw + 14), yc + TOP, bw, 74, t, s, "teal", 13.2, 10.4))

    yd = yc + block_h(1, 74, 0) + 28
    b.append(arrow_down(760, yc + block_h(1, 74, 0), yd))
    b.append(container(28, yd, 1444, block_h(1, 58, 0), "D", "输出与观测", "cyan",
                       subtitle="裁剪结果只影响模型视图，原始会话与工具记录保持完整"))
    out = [
        ("最终模型输入", "system + 裁剪后的历史 → 模型请求"),
        ("context_prepared 事件", "预算分项 · 压缩阶段 · 前后工具结果 token"),
        ("Trace 可视化", "前端运行页展示分项 token 与压缩阶段"),
    ]
    ow = (1444 - 40 - 2 * 16) / 3
    for i, (t, s) in enumerate(out):
        b.append(card(48 + i * (ow + 16), yd + TOP, ow, 58, t, s, "cyan", 13.2, 10.6))

    ny = yd + block_h(1, 58, 0) + 32
    b.append(note_line(760, ny, "例：单轮 shell 输出 120k 字符 → 截断为首尾各 8k + 压缩标记；仍超预算 → 旧前缀摘要 + 近期保留；再超 → 丢弃最早用户轮次",
                       colour="#64748B", size=12.5))
    b.append(note_line(760, ny + 26, "恢复时：检查点中的 model_messages 作为起点，下一轮重新走 prepare_step，摘要沿用 kv 中已保存的版本",
                       colour="#94A3B8", size=12))
    return svg_doc(W, H, b)


# ============================================================== 04 memory =====
def build_memory() -> str:
    W, H = 1520, 730
    b: list[str] = header(W, "记忆体系 · 分层与候选审核生命周期")

    ya = 56
    rows_l = rows(ya + TOP, 4, 56, 12)
    hh = block_h(4, 56, 12)
    b.append(container(28, ya, 720, hh, "A", "四层记忆 · 分开治理、分别注入", "purple",
                       subtitle="不是一份大文本，而是四种不同生命周期的事实"))
    layers = [
        ("消息 Messages", "会话原文 · 经分层压缩后进入上下文"),
        ("长期记忆 Memories", "SQLite + memory/*.md · 候选审核后生效"),
        ("核心记忆 CORE.md", "稳定事实与偏好 · 修订保留版本"),
        ("Wiki / Task", "带来源项目知识 · Task Spec 版本绑定"),
    ]
    for i, (t, s) in enumerate(layers):
        b.append(card(48, rows_l[i], 680, 56, t, s, "purple", 14, 11.2))

    b.append(container(772, ya, 700, hh, "B", "长期记忆检索 · 最多 5 条已审核摘要", "teal",
                       subtitle="混合召回，嵌入不可用时降级不阻断 Run"))
    search = [
        ("FTS5 trigram", "bm25 召回 · 2 字短中文查询 LIKE 兜底"),
        ("向量召回（可选）", "嵌入服务 · 余弦 ≥ 0.25 · 失败降级 FTS5"),
        ("RRF 融合", "1/(60+rank) 合并 FTS 与向量排名"),
        ("过滤与注入", "仅 active 且有 review · 摘要线索注入系统提示"),
    ]
    for i, (t, s) in enumerate(search):
        b.append(card(792, rows_l[i], 660, 56, t, s, "teal", 14, 11.2))

    yc = ya + hh + 28
    b.append(container(28, yc, 1444, block_h(1, 112, 0), "C", "候选审核生命周期（长期记忆 / Wiki / Skill）", "amber",
                       subtitle="先生成 candidate，必须通过 5 项人工检查才进入 active"))
    flow = [
        ("来源", "post_run 反思\nmemory_create / wiki_propose\n用户手动 propose", "blue"),
        ("candidate 候选", "risk_flags 自动扫描\n敏感信息 / 提示注入\n不进入模型上下文", "amber"),
        ("5 项人工检查", "relevance · source\napplicability\n敏感信息 · 提示注入", "amber"),
        ("active 生效", "写入 FTS / 向量 / Markdown\n进入后续 Run 上下文", "teal"),
        ("版本与隔离", "superseded / archived\nquarantined\n保留版本链可回滚", "cyan"),
    ]
    fw = (1444 - 40 - 4 * 26) / 5
    for i, (t, s, col) in enumerate(flow):
        x = 48 + i * (fw + 26)
        b.append(card(x, yc + TOP, fw, 112, t, s, col, 14.2, 11))
        if i < len(flow) - 1:
            b.append(arrow_right(x + fw, x + fw + 26, yc + TOP + 56))

    ny = yc + block_h(1, 112, 0) + 30
    b.append(note_line(760, ny, "不通过任一项 → quarantined（不进入上下文）；active > 50 条 → 维护模型按保留分数归档，无模型时记录 deferred",
                       colour="#64748B", size=12.5))
    b.append(note_line(760, ny + 26, "反思触发：内容 ≥ 240 字 或 命中持久偏好关键词（prefer / remember / 记住 / 偏好 …）；标题+摘要 Jaccard ≥ 0.72 去重合并",
                       colour="#64748B", size=12.5))
    b.append(note_line(760, ny + 52, "版本链：修订生成新记录并 supersedes 旧版；隔离后不再注入，但历史与来源仍可追溯",
                       colour="#94A3B8", size=12))
    return svg_doc(W, H, b)


# ============================================================== 05 tools ======
def build_tools() -> str:
    W, H = 1520, 760
    b: list[str] = header(W, "工具治理 · 三层工具与审批门")

    ya = 56
    rows_a = rows(ya + TOP, 4, 54, 12)
    ha = block_h(4, 54, 12)
    b.append(container(28, ya, 452, ha, "A", "常驻核心工具", "teal", subtitle="每步模型可见，无需激活"))
    core = [
        ("文件", "read_file · list_files · write_file"),
        ("命令与网络", "shell · web_search · get_current_time"),
        ("任务", "task_create · task_update · task_get · task_list"),
        ("发现", "tool_catalog"),
    ]
    for i, (t, s) in enumerate(core):
        b.append(card(48, rows_a[i], 412, 54, t, s, "teal", 14, 11))

    b.append(container(504, ya, 472, ha, "B", "可选工具 · tool_catalog 激活", "blue",
                       subtitle="每次最多激活 8 个，恢复时沿用 activated_tools"))
    opt = [
        ("记忆", "memory_* · core_memory_*"),
        ("Wiki / 证据", "wiki_* · evidence_*"),
        ("自动化 / 历史", "automation_* · history_* · session_search"),
        ("网络 / 发布 / Skill", "http_request · artifact_publish · skill_read"),
    ]
    for i, (t, s) in enumerate(opt):
        b.append(card(524, rows_a[i], 432, 54, t, s, "blue", 14, 11))

    b.append(container(1000, ya, 472, ha, "C", "动态工具 · 激活后可见", "purple",
                       subtitle="MCP 与电脑操作按需加入工具集"))
    rows_c = rows(ya + TOP, 3, 68, 12)
    dyn = [
        ("MCP 工具", "mcp__server__tool · 权限 allowed / human_approval / forbidden"),
        ("电脑操作", "computer_observe / click / type / key / scroll / open_app …"),
        ("激活状态", "按 Run 持久化；恢复的 Run 继续使用同一激活集合"),
    ]
    for i, (t, s) in enumerate(dyn):
        b.append(card(1020, rows_c[i], 432, 68, t, s, "purple", 14, 11))

    yd = ya + ha + 28
    b.append(arrow_down(760, ya + ha, yd))
    b.append(container(28, yd, 1444, block_h(1, 72, 0), "D", "执行前检查顺序（工具侧的强制判断）", "amber",
                       subtitle="模型只能提议；每一道门都由 Host 判断"))
    gates = [
        ("① benchmark", "固定 4 个\n本地仓库工具"),
        ("② plan 白名单", "PLAN_ALLOWED_\nTOOLS"),
        ("③ 可见性", "核心 ∪ 已激活\n未激活提示先 catalog"),
        ("④ 审批", "permission_rules\n+ HMAC 参数绑定"),
        ("⑤ 沙箱", "路径 / 环境 / 参数\nSSRF 校验"),
        ("⑥ 执行", "记录证据\n写回 tool 消息"),
    ]
    gw = (1444 - 40 - 5 * 14) / 6
    for i, (t, s) in enumerate(gates):
        b.append(card(48 + i * (gw + 14), yd + TOP, gw, 72, t, s, "amber", 13.2, 10.4))

    ye = yd + block_h(1, 72, 0) + 24
    b.append(container(28, ye, 1444, block_h(1, 66, 0), "E", "双层边界 · 文件与进程", "rose",
                       subtitle="需要隔离但平台不支持时直接拒绝，绝不降级裸执行"))
    bounds = [
        ("文件边界", "resolve 折叠 .. 与符号链接\n必须仍在 workspace 内"),
        ("进程边界", "POSIX 风格命令切分 · 环境变量白名单\nmacOS Seatbelt · 非 macOS 拒绝"),
        ("网络边界", "SSRF 校验拒绝私网/回环\n重定向复检 · MCP 域名白名单"),
        ("审批作用域", "once / run / conversation / global\n无规则待审批 · 持久规则需系统密钥"),
    ]
    bw = (1444 - 40 - 3 * 14) / 4
    for i, (t, s) in enumerate(bounds):
        b.append(card(48 + i * (bw + 14), ye + TOP, bw, 66, t, s, "rose", 13.2, 10.4))
    return svg_doc(W, H, b)


# ============================================================== 06 skills =====
def build_skills() -> str:
    W, H = 1520, 700
    b: list[str] = header(W, "Skill 自进化 · 人类门控的 RSI 闭环")

    ya = 56
    b.append(container(28, ya, 1444, block_h(1, 108, 0), "A", "候选提炼 · 人工审核", "blue",
                       subtitle="成功轨迹 → 候选 → 5 项人工检查；永不自动启用"))
    a1 = [
        ("① 成功 Run 轨迹", "≥ 2 个有效工具步骤\n工具名+参数键签名聚合\nJaccard≥0.8 合并"),
        ("② 生成 instructions", "模板或模型蒸馏\n过滤密钥/绝对路径\n扫描风险标记"),
        ("③ skill_candidates", "observing → ready\n永不自动启用\n保留 example_run_ids"),
        ("④ 人工 5 项审核", "relevance / source / applicability\n敏感信息 / 提示注入\n源 Run 必须存在"),
        ("⑤ 通过 / 隔离", "approved 才可进入 RSI\n风险或来源不通过\n→ quarantined"),
    ]
    aw = (1444 - 40 - 4 * 18) / 5
    for i, (t, s) in enumerate(a1):
        x = 48 + i * (aw + 18)
        b.append(card(x, ya + TOP, aw, 108, t, s, "blue", 13.2, 10.6))
        if i < len(a1) - 1:
            b.append(arrow_right(x + aw, x + aw + 18, ya + TOP + 54))

    yb = ya + block_h(1, 108, 0) + 28
    b.append(arrow_down(760, ya + block_h(1, 108, 0), yb))
    b.append(container(28, yb, 1444, block_h(1, 108, 0), "B", "RSI 受控评测（skill_rsi）", "purple",
                       subtitle="dev 集迭代 → 冻结 winner → holdout 验证 → 统计门槛 → 消融归因"))
    a2 = [
        ("① dev 集 A/B", "单点编辑（anchor 唯一）\n每轮最多 1 处改动\n通过才接受，≤3 轮"),
        ("② 冻结 winner", "回归集对照 incumbent\n禁止再提议\n冻结后不可改"),
        ("③ holdout 集", "≥8 题 · 每题重复 ≥2\n拒绝已暴露样本\n防过拟合/污染"),
        ("④ 统计门槛", "bootstrap 95% CI 下界>0\n符号检验 p≤0.05\n成本端 Bonferroni"),
        ("⑤ 消融与归因", "逐条撤销消融\nShapley 归因\n交互项分析"),
    ]
    for i, (t, s) in enumerate(a2):
        x = 48 + i * (aw + 18)
        b.append(card(x, yb + TOP, aw, 108, t, s, "purple", 13.2, 10.6))
        if i < len(a2) - 1:
            b.append(arrow_right(x + aw, x + aw + 18, yb + TOP + 54))

    ny = yb + block_h(1, 108, 0) + 28
    b.append(note_line(760, ny, "发布门槛：样本量 · 质量提升 CI 下界 > 0 · token / 调用增幅 ≤ 125% · 无家族退化 · 不劣于无 Skill · 不劣于 incumbent",
                       colour="#64748B", size=12.5))
    b.append(note_line(760, ny + 26, "未通过 → rejected；通过 → awaiting_review；人工复核通过才安装并写入版本历史",
                       colour="#64748B", size=12.5))

    yc = ny + 52
    b.append(container(28, yc, 1444, block_h(1, 62, 0), "C", "发布与回滚", "teal",
                       subtitle="所有实验、版本、哈希与人工复核记录可追溯"))
    a3 = [
        ("人工复核 review", "5 项检查全 true · winner_hash 校验"),
        ("版本化安装", "_install_skill · skill_versions 记录"),
        ("rollback", "恢复旧版为新版本 / 停用"),
        ("失败闭环", "rejected / cancelled / failed 保留实验记录"),
    ]
    w3 = (1444 - 40 - 3 * 14) / 4
    for i, (t, s) in enumerate(a3):
        b.append(card(48 + i * (w3 + 14), yc + TOP, w3, 62, t, s, "teal", 13.2, 10.6))
    return svg_doc(W, H, b)


# ============================================================== 07 state ======
def build_state() -> str:
    W, H = 1520, 690
    b: list[str] = header(W, "Run 状态机 · 检查点与恢复")

    ya = 56
    rows_a = rows(ya + TOP, 4, 52, 10)
    ha = block_h(4, 52, 10)
    b.append(container(28, ya, 720, ha, "A", "Run 状态与流转", "blue",
                       subtitle="pending → running → 终态；恢复创建新 Run 而非复活旧 Run"))
    states = [
        ("pending", "已创建，等待执行", "slate"),
        ("running", "执行循环中，持续保存检查点", "blue"),
        ("completed", "模型不再调用工具，正常结束", "teal"),
        ("failed / cancelled / interrupted", "异常 / 取消 / 主动中断（保留检查点）", "rose"),
    ]
    for i, (t, s, col) in enumerate(states):
        b.append(card(48, rows_a[i], 680, 52, t, s, col, 14, 11))

    b.append(container(772, ya, 700, ha, "B", "检查点保存什么（state 字段）", "cyan",
                       subtitle="模型请求前 + 每轮工具执行后各保存一次"))
    ck = [
        ("model_messages", "恢复时作为模型输入起点"),
        ("usage · model_calls", "累计 token 与调用次数，继承预算"),
        ("next_step", "下一步序号，跳过已完成步骤"),
        ("activated_tools · plan_task_id", "已激活工具与计划任务引用"),
    ]
    for i, (t, s) in enumerate(ck):
        b.append(card(792, rows_a[i], 660, 52, t, s, "cyan", 14, 11))

    ny0 = ya + ha + 28
    b.append(note_line(760, ny0, "终态中的 failed / cancelled / interrupted 若存在检查点，可经 run.recover 恢复",
                       colour="#64748B", size=12.5))

    yc = ny0 + 26
    b.append(arrow_down(760, yc - 22, yc))
    b.append(container(28, yc, 1444, block_h(1, 96, 0), "C", "恢复边界 · run.recover 做了什么", "teal",
                       subtitle="校验 → 创建新 Run → 克隆检查点 → 从 next_step 继续"))
    rec = [
        ("① 校验", "status ∈ failed /\ncancelled / interrupted"),
        ("② 读取检查点", "checkpoints 表按 run_id\n取最新状态"),
        ("③ 创建新 Run", "recovered_from_run_id\n指向旧 Run"),
        ("④ 克隆状态", "model_messages / usage /\nnext_step / activated_tools"),
        ("⑤ 继续执行", "从 next_step 继续\n沿用预算与模型调用数"),
    ]
    rw = (1444 - 40 - 4 * 20) / 5
    for i, (t, s) in enumerate(rec):
        x = 48 + i * (rw + 20)
        b.append(card(x, yc + TOP, rw, 96, t, s, "teal", 13.2, 10.6))
        if i < len(rec) - 1:
            b.append(arrow_right(x + rw, x + rw + 20, yc + TOP + 48))

    ny = yc + block_h(1, 96, 0) + 30
    b.append(note_line(760, ny, "不能恢复的情况：Run 未跑到任何检查点、检查点缺失、或状态不是上述三种终态",
                       colour="#64748B", size=12.5))
    b.append(note_line(760, ny + 26, "自动化场景：服务重启时已运行的自动化 Run 标 interrupted 不重放；尚未开始的 pending Run 恢复一次",
                       colour="#94A3B8", size=12))
    return svg_doc(W, H, b)


# ============================================================== 08 plan ======
def build_plan() -> str:
    W, H = 1520, 630
    b: list[str] = header(W, "计划模式与两道关口 · 模型提议，Host 决策")

    ya = 56
    b.append(container(28, ya, 600, block_h(2, 100, 10), "A", "普通模式 vs 计划模式", "blue",
                       subtitle="差别在工具白名单与是否必须产出 pending Task"))
    rows_a = rows(ya + TOP, 2, 100, 10)
    rows_b = rows(ya + TOP, 3, 66, 10)
    hb = block_h(3, 66, 10)
    ha = block_h(2, 100, 10)
    rows_p = [
        ("普通模式", "全部可见工具（核心 ∪ 已激活）\n模型可写文件 / 执行命令\n直接进入执行闭环", "teal"),
        ("计划模式", "仅 PLAN_ALLOWED_TOOLS 白名单\n只调研、不产生副作用\n必须调用 task_create 生成 pending Task", "purple"),
    ]
    for i, (t, s, col) in enumerate(rows_p):
        b.append(card(48, rows_a[i], 560, 100, t, s, col, 14.5, 11.2))

    b.append(container(652, ya, 820, hb, "B", "两道关口", "amber",
                       subtitle="计划确认与工具审批，均由人工决定"))
    gates = [
        ("关口一 · 计划确认", "task.plan_accept / task.plan_reject\n用户确认后才把 pending Task 转 active；退回则保留记录"),
        ("关口二 · 工具审批", "approval.required → 前端允许/拒绝\n作用域 once / run / conversation / global"),
        ("Host 兜底", "计划模式白名单在 ToolExecutor 二次校验；\n模型未显式建任务时从回答列表行解析生成 pending Task"),
    ]
    for i, (t, s) in enumerate(gates):
        b.append(card(672, rows_b[i], 780, 66, t, s, "amber", 14, 11))

    yc = ya + max(ha, hb) + 28
    b.append(arrow_down(760, ya + max(ha, hb), yc))
    b.append(container(28, yc, 1444, block_h(1, 86, 0), "C", "计划模式一次完整流程", "purple",
                       subtitle="计划阶段只读 → 人工确认 → 执行阶段按 Task Spec 推进"))
    steps = [
        ("① 用户选计划模式", "conversation.send\nmode=plan"),
        ("② 只读调研", "白名单工具\nread_file / list_files …"),
        ("③ 生成计划", "task_create\n步骤 + 约束 + 验收"),
        ("④ 用户确认", "task.plan_accept\n或 plan_reject"),
        ("⑤ 执行", "Task=active\n按步骤推进并更新"),
    ]
    pw = (1444 - 40 - 4 * 22) / 5
    for i, (t, s) in enumerate(steps):
        x = 48 + i * (pw + 22)
        b.append(card(x, yc + TOP, pw, 86, t, s, "purple", 13.2, 10.8))
        if i < len(steps) - 1:
            b.append(arrow_right(x + pw, x + pw + 22, yc + TOP + 43))
    ny = yc + block_h(1, 86, 0) + 30
    b.append(note_line(760, ny, "Task Spec 的 goal / constraints / success_criteria 由 Agent 不可修改，用户修改走 task.spec_revise 生成新版本，Run 绑定创建时版本",
                       colour="#64748B", size=12.5))
    return svg_doc(W, H, b)


# ============================================================== 09 approval ===
def build_approval() -> str:
    W, H = 1520, 690
    b: list[str] = header(W, "审批与权限 · 异步等待、作用域与 HMAC 绑定")

    ya = 56
    rows_a = rows(ya + TOP, 6, 40, 8)
    ha = block_h(6, 40, 8)
    b.append(container(28, ya, 600, ha, "A", "哪些工具会触发审批", "rose",
                       subtitle="写入、命令、外网、持久化与桌面操作"))
    trig = [
        ("写文件", "write_file"),
        ("执行命令", "shell"),
        ("外网请求", "http_request 的非 GET/HEAD"),
        ("电脑操作", "computer_*（除 observe）"),
        ("持久化工具", "memory_create/update · core_memory_* · automation_*"),
        ("MCP 人审", "权限为 human_approval 的 MCP 工具"),
    ]
    for i, (t, s) in enumerate(trig):
        b.append(card(48, rows_a[i], 560, 40, t, s, "rose", 13.2, 10.6))

    b.append(container(652, ya, 820, ha, "B", "审批判定与异步等待", "amber",
                       subtitle="permission_rules 按工具名 + 完整参数匹配"))
    flow = [
        ("① 规范化参数", "JSON sort_keys + 紧凑分隔符"),
        ("② HMAC 匹配", "sha256 签名，避免持久化明文参数"),
        ("③ 作用域选择", "run > conversation > global；同域取最新"),
        ("④ 判定", "allow 放行 · deny 拒绝 · 无规则 → 待审批"),
        ("⑤ 异步等待", "approval_waiters future 挂起，前端选择后唤醒"),
        ("⑥ 写规则", "_resolve_approval 记录 once / run / conversation / global"),
    ]
    for i, (t, s) in enumerate(flow):
        b.append(card(672, rows_a[i], 780, 40, t, s, "amber", 13.2, 10.6))

    yc = ya + ha + 28
    b.append(arrow_down(760, ya + ha, yc))
    b.append(container(28, yc, 1444, block_h(1, 82, 0), "C", "审批生命周期", "teal",
                       subtitle="等待期间 Run 挂起，不轮询、不超时丢弃"))
    life = [
        ("触发", "工具需要审批且无持久规则", "blue"),
        ("挂起", "future 等待 + 广播 approval.required", "amber"),
        ("人工选择", "允许 / 拒绝 + 作用域", "purple"),
        ("写规则", "permission_rules 持久化", "cyan"),
        ("唤醒 Run", "广播 approval.resolved 继续执行", "teal"),
    ]
    lw = (1444 - 40 - 4 * 24) / 5
    for i, (t, s, col) in enumerate(life):
        x = 48 + i * (lw + 24)
        b.append(card(x, yc + TOP, lw, 82, t, s, col, 13.5, 10.8))
        if i < len(life) - 1:
            b.append(arrow_right(x + lw, x + lw + 24, yc + TOP + 41))
    ny = yc + block_h(1, 82, 0) + 30
    b.append(note_line(760, ny, "持久规则需要 OS 保护签名密钥（macOS Keychain / Windows DPAPI），否则只允许 once",
                       colour="#64748B", size=12.5))
    b.append(note_line(760, ny + 26, "HMAC 绑定完整参数：命令或参数改动即视为新调用，必须重新审批；旧版规则不匹配时要求人工复核",
                       colour="#94A3B8", size=12))
    return svg_doc(W, H, b)


# ============================================================== 10 automation ==
def build_automation() -> str:
    W, H = 1520, 600
    b: list[str] = header(W, "自动化调度 · 幂等认领与重启恢复")

    ya = 56
    b.append(container(28, ya, 1444, block_h(1, 108, 0), "A", "调度循环", "blue",
                       subtitle="后台每秒检查到期任务；与普通 Run 共用执行循环"))
    sched = [
        ("① 查询到期", "status='active'\nAND next_run_at <= now"),
        ("② 认领", "BEGIN IMMEDIATE\n事务内检查并更新"),
        ("③ 去重", "同源未完成 Run / 同\nscheduled_for 已存在 → 跳过"),
        ("④ 创建", "会话消息 + Run(pending)\n+ occurrence 记录"),
        ("⑤ 推进", "计算 next_run_at\n支持 once/interval/cron"),
    ]
    sw = (1444 - 40 - 4 * 22) / 5
    for i, (t, s) in enumerate(sched):
        x = 48 + i * (sw + 22)
        b.append(card(x, ya + TOP, sw, 108, t, s, "blue", 13.5, 10.8))
        if i < len(sched) - 1:
            b.append(arrow_right(x + sw, x + sw + 22, ya + TOP + 54))

    yb = ya + block_h(1, 108, 0) + 28
    b.append(arrow_down(760, ya + block_h(1, 108, 0), yb))
    rows_t = rows(yb + TOP, 4, 40, 8)
    hb = block_h(4, 40, 8)
    b.append(container(28, yb, 700, hb, "B", "触发方式与去重键", "purple", subtitle="occurrence 记录每次触发"))
    trig = [
        ("once", "单次执行，执行后 status=completed"),
        ("interval", "按固定间隔计算下一次 next_run_at"),
        ("cron", "cron-utils 解析 + IANA 时区"),
        ("幂等键", "trigger_id = sha256(automation_id + '\\0' + scheduled_for)"),
    ]
    for i, (t, s) in enumerate(trig):
        b.append(card(48, rows_t[i], 660, 40, t, s, "purple", 13.2, 10.6))

    b.append(container(756, yb, 716, hb, "C", "重启恢复语义", "teal", subtitle="不重放已开始的自动化 Run"))
    rec = [
        ("已运行 (running)", "标记 interrupted，不重放；可人工 run.recover"),
        ("待开始 (pending)", "恢复执行一次"),
        ("occurrence 已存在", "认领时直接跳过，避免重复触发"),
        ("失败与取消", "记录在 runs 与事件中，可查看原因"),
    ]
    for i, (t, s) in enumerate(rec):
        b.append(card(776, rows_t[i], 676, 40, t, s, "teal", 13.2, 10.6))

    ny = yb + hb + 30
    b.append(note_line(760, ny, "自动化触发的 Run 与普通 Run 使用同一套预算、检查点、审批与 post_run 后处理",
                       colour="#64748B", size=12.5))
    return svg_doc(W, H, b)


# ============================================================== 11 post_run ====
def build_post_run() -> str:
    W, H = 1520, 600
    b: list[str] = header(W, "post_run 后处理 · 记忆反思、维护与 Skill 学习")

    ya = 56
    b.append(container(28, ya, 1444, block_h(1, 72, 0), "A", "触发时机", "blue",
                       subtitle="Run 完成后异步执行，不阻塞用户看到最终回答"))
    trig = [
        ("post_run_started", "事件记录开始"),
        ("记忆反思", "should_reflect 为真才调用模型"),
        ("记忆维护", "active > 50 条时触发"),
        ("Skill 学习", "scan_completed_runs + learn"),
        ("RSI after_run", "Run 读过 Skill 时进入评估队列"),
    ]
    tw = (1444 - 40 - 4 * 14) / 5
    for i, (t, s) in enumerate(trig):
        b.append(card(48 + i * (tw + 14), ya + TOP, tw, 72, t, s, "blue", 13.2, 10.8))

    yb = ya + block_h(1, 72, 0) + 28
    b.append(arrow_down(760, ya + block_h(1, 72, 0), yb))
    rows_t = rows(yb + TOP, 4, 40, 8)
    hb = block_h(4, 40, 8)
    b.append(container(28, yb, 700, hb, "B", "记忆反思 · 生成候选", "amber",
                       subtitle="反思模型抽取 memories 与 core_updates"))
    mem = [
        ("输入", "用户消息 + 最终回答"),
        ("触发条件", "≥ 240 字 或 命中持久偏好关键词"),
        ("产出", "候选记忆 + 核心记忆更新提案"),
        ("去重", "标题+摘要 Jaccard ≥ 0.72 合并"),
    ]
    for i, (t, s) in enumerate(mem):
        b.append(card(48, rows_t[i], 660, 40, t, s, "amber", 13.2, 10.6))

    b.append(container(756, yb, 716, hb, "C", "Skill 学习 · 候选提炼", "purple",
                       subtitle="只从成功且可复用的轨迹里提炼"))
    sk = [
        ("过滤", "≥ 2 个有效工具步骤的成功 Run"),
        ("签名与合并", "工具名 + 参数键签名，Jaccard ≥ 0.8 合并"),
        ("状态", "成功 1 次 observing · 2 次 ready"),
        ("蒸馏", "可选模型生成结构化 instructions，过滤密钥/路径"),
    ]
    for i, (t, s) in enumerate(sk):
        b.append(card(776, rows_t[i], 676, 40, t, s, "purple", 13.2, 10.6))

    ny = yb + hb + 30
    b.append(note_line(760, ny, "辅助模型用量单独记录：auxiliary_model_completed 事件与 run_insights 汇总，不混入主模型调用统计",
                       colour="#64748B", size=12.5))
    b.append(note_line(760, ny + 26, "post_run 失败只写 post_run_failed 事件，不影响已完成 Run 的状态与最终回答",
                       colour="#94A3B8", size=12))
    return svg_doc(W, H, b)


# ============================================================== 12 mcp =======
def build_mcp() -> str:
    W, H = 1520, 600
    b: list[str] = header(W, "MCP 接入 · 进程管理、工具发现与失败语义")

    ya = 56
    b.append(container(28, ya, 1444, block_h(1, 104, 0), "A", "MCP 进程与调用", "blue",
                       subtitle="与 shell 共用 SandboxSupervisor 校验"))
    m = [
        ("① 启动", "读取 mcp.json 配置\nSandboxSupervisor.prepare_launch"),
        ("② 握手", "initialize → initialized\ntools/list 发现工具"),
        ("③ 调用", "tools/call\n单 in-flight · 读取循环"),
        ("④ 刷新", "notifications/tools/\nlist_changed 异步刷新"),
        ("⑤ 失败", "重启进程但不重发调用\n明确结果不确定"),
    ]
    mw = (1444 - 40 - 4 * 20) / 5
    for i, (t, s) in enumerate(m):
        x = 48 + i * (mw + 20)
        b.append(card(x, ya + TOP, mw, 104, t, s, "blue", 13.5, 10.8))
        if i < len(m) - 1:
            b.append(arrow_right(x + mw, x + mw + 20, ya + TOP + 52))

    yb = ya + block_h(1, 104, 0) + 28
    b.append(arrow_down(760, ya + block_h(1, 104, 0), yb))
    rows_t = rows(yb + TOP, 4, 40, 8)
    hb = block_h(4, 40, 8)
    b.append(container(28, yb, 700, hb, "B", "工具命名与权限", "purple", subtitle="mcp__server__tool 形式暴露"))
    n = [
        ("命名", "mcp__<server>__<tool>，避免与内置工具冲突"),
        ("权限", "allowed / human_approval / forbidden"),
        ("filesystem=host", "强制走人工审批"),
        ("工具激活", "经 tool_catalog 激活后才对模型可见"),
    ]
    for i, (t, s) in enumerate(n):
        b.append(card(48, rows_t[i], 660, 40, t, s, "purple", 13.2, 10.6))

    b.append(container(756, yb, 716, hb, "C", "故障与边界", "rose", subtitle="宁可明确失败，不假装成功"))
    f = [
        ("调用失败", "不自动重试；返回结果不确定并提示人工确认"),
        ("进程退出", "重启并重新握手，工具列表重新发现"),
        ("环境变量", "只继承白名单变量 + 配置显式添加"),
        ("网络", "可选域名白名单；非 macOS 隔离不可用则拒绝启动"),
    ]
    for i, (t, s) in enumerate(f):
        b.append(card(776, rows_t[i], 676, 40, t, s, "rose", 13.2, 10.6))

    ny = yb + hb + 30
    b.append(note_line(760, ny, "MCP 与内置工具在 ToolExecutor 中走同一套检查顺序：benchmark → plan 白名单 → 可见性 → 审批 → 沙箱 → 执行",
                       colour="#64748B", size=12.5))
    return svg_doc(W, H, b)


# ============================================================== 13 computer ===
def build_computer() -> str:
    W, H = 1520, 600
    b: list[str] = header(W, "桌面操作 · 观察-行动循环与停滞守卫")

    ya = 56
    b.append(container(28, ya, 1444, block_h(1, 104, 0), "A", "观察 → 行动循环", "purple",
                       subtitle="先 observe 拿 observation，再基于元素引用操作"))
    c = [
        ("① computer_observe", "截图 + 元素树\n生成 observation_id"),
        ("② 选择元素", "基于元素引用定位\n不盲点坐标"),
        ("③ 动作", "click / type / key /\nscroll / open_app …"),
        ("④ 校验", "动作必须携带最新\nobservation_id，否则 stale"),
        ("⑤ 再观察", "画面变化指纹\n判断是否推进"),
    ]
    cw = (1444 - 40 - 4 * 20) / 5
    for i, (t, s) in enumerate(c):
        x = 48 + i * (cw + 20)
        b.append(card(x, ya + TOP, cw, 104, t, s, "purple", 13.2, 10.8))
        if i < len(c) - 1:
            b.append(arrow_right(x + cw, x + cw + 20, ya + TOP + 52))

    yb = ya + block_h(1, 104, 0) + 28
    b.append(arrow_down(760, ya + block_h(1, 104, 0), yb))
    rows_t = rows(yb + TOP, 4, 40, 8)
    hb = block_h(4, 40, 8)
    b.append(container(28, yb, 700, hb, "B", "独占与安全边界", "amber",
                       subtitle="电脑操作需要人工许可与独占租约"))
    g = [
        ("独占", "文件锁租约，同一时刻只允许一个会话操作电脑"),
        ("会话校验", "session_id 防止不同会话串台"),
        ("审批", "除 observe / open_app / focus_app 外需审批"),
        ("平台", "仅 macOS 启用，Swift helper 经 stdio JSON 通信"),
    ]
    for i, (t, s) in enumerate(g):
        b.append(card(48, rows_t[i], 660, 40, t, s, "amber", 13.2, 10.6))

    b.append(container(756, yb, 716, hb, "C", "停滞守卫 · ComputerStagnationGuard", "rose",
                       subtitle="避免无效循环耗尽预算"))
    h = [
        ("连续失败", "同一错误码连续 3 次 → computer_stagnation"),
        ("画面不变", "动作后连续 3 次观察指纹相同 → 停止"),
        ("指纹内容", "active_app + windows + elements 的结构化哈希"),
        ("连续观察", "只观察不动作不计入停滞"),
    ]
    for i, (t, s) in enumerate(h):
        b.append(card(776, rows_t[i], 676, 40, t, s, "rose", 13.2, 10.6))

    ny = yb + hb + 30
    b.append(note_line(760, ny, "观察结果作为证据保存；截图存放在数据目录 screenshots，前端运行页可查看",
                       colour="#64748B", size=12.5))
    return svg_doc(W, H, b)


# ============================================================== 14 events =====
def build_events() -> str:
    W, H = 1520, 580
    b: list[str] = header(W, "可观测性 · 事件、Trace 与证据")

    ya = 56
    b.append(container(28, ya, 1444, block_h(1, 100, 0), "A", "事件流 · events 表持久化", "blue",
                       subtitle="按 Run 顺序记录，前端可回放"))
    groups = [
        ("运行生命周期", "agent_started · agent_completed\nagent_failed · run_recovered", "blue"),
        ("模型与上下文", "context_prepared · model_request\nassistant_message · auxiliary_model_completed", "purple"),
        ("工具与审批", "tool_call · tool_result\napproval_requested · approval_resolved", "amber"),
        ("预算与后处理", "run_budget_warning / finalizing / exceeded\npost_run_started / completed / failed", "teal"),
    ]
    gw = (1444 - 40 - 3 * 16) / 4
    for i, (t, s, col) in enumerate(groups):
        b.append(card(48 + i * (gw + 16), ya + TOP, gw, 100, t, s, col, 13.5, 10.8))

    yb = ya + block_h(1, 100, 0) + 28
    b.append(arrow_down(760, ya + block_h(1, 100, 0), yb))
    rows_t = rows(yb + TOP, 4, 40, 8)
    hb = block_h(4, 40, 8)
    b.append(container(28, yb, 700, hb, "B", "Trace · trace.get", "cyan", subtitle="汇总 + 事件 + 可选模型请求"))
    tr = [
        ("汇总", "步骤数 · 工具调用 · 用量 · 预算轨迹"),
        ("事件", "按 sequence 返回，支持按步骤查看"),
        ("模型请求", "include_model_requests 可看持久化输入"),
        ("用量洞察", "run_insights 汇总主模型与辅助调用"),
    ]
    for i, (t, s) in enumerate(tr):
        b.append(card(48, rows_t[i], 660, 40, t, s, "cyan", 13.2, 10.6))

    b.append(container(756, yb, 716, hb, "C", "证据 · evidence 表", "teal",
                       subtitle="工具结果原文与哈希，便于核对结论"))
    ev = [
        ("字段", "run_id · tool_call_id · task_step · content_sha256"),
        ("用途", "核对最终结论依据 · evidence_search 检索"),
        ("保留", "默认最多 10000 条，超出按时间淘汰"),
        ("关联", "与 Run、会话、任务步骤关联"),
    ]
    for i, (t, s) in enumerate(ev):
        b.append(card(776, rows_t[i], 676, 40, t, s, "teal", 13.2, 10.6))

    ny = yb + hb + 30
    b.append(note_line(760, ny, "前端「运行」页：时间线回放事件 · 查看上下文预算与压缩阶段 · 查看工具输入输出与证据哈希",
                       colour="#64748B", size=12.5))
    return svg_doc(W, H, b)


# ============================================================== 15 task =======
def build_task() -> str:
    W, H = 1520, 580
    b: list[str] = header(W, "任务状态 · Task Spec 版本与绑定")

    ya = 56
    b.append(container(28, ya, 1444, block_h(1, 100, 0), "A", "Task 结构", "blue",
                       subtitle="目标、约束、验收、步骤与状态"))
    parts = [
        ("Task Spec", "goal · constraints · success_criteria\n由用户修改，生成新版本", "amber"),
        ("步骤 Steps", "id · title · status\npending / in_progress / completed", "purple"),
        ("运行态", "state · key_facts · run_ids\nspec_bindings 记录 Run 绑定版本", "teal"),
        ("状态", "pending / active / blocked\ncompleted / cancelled", "cyan"),
    ]
    pw = (1444 - 40 - 3 * 16) / 4
    for i, (t, s, col) in enumerate(parts):
        b.append(card(48 + i * (pw + 16), ya + TOP, pw, 100, t, s, col, 13.5, 10.8))

    yb = ya + block_h(1, 100, 0) + 28
    b.append(arrow_down(760, ya + block_h(1, 100, 0), yb))
    rows_t = rows(yb + TOP, 4, 40, 8)
    hb = block_h(4, 40, 8)
    b.append(container(28, yb, 700, hb, "B", "谁可以改什么", "amber", subtitle="Agent 与用户权限分离"))
    who = [
        ("Agent 可改", "steps 进度 · state · key_facts · title/description"),
        ("Agent 不可改", "goal · constraints · success_criteria"),
        ("用户修改", "task.spec_revise 生成 spec_revision +1"),
        ("Run 绑定", "spec_bindings[run_id] = 创建时版本"),
    ]
    for i, (t, s) in enumerate(who):
        b.append(card(48, rows_t[i], 660, 40, t, s, "amber", 13.2, 10.6))

    b.append(container(756, yb, 716, hb, "C", "计划模式与 Task 的关系", "purple",
                       subtitle="计划模式的产物就是一个 pending Task"))
    plan = [
        ("生成", "task_create 或从回答列表行解析"),
        ("确认", "task.plan_accept → active"),
        ("退回", "task.plan_reject → 保留记录"),
        ("推进", "执行 Run 按步骤更新并写回"),
    ]
    for i, (t, s) in enumerate(plan):
        b.append(card(776, rows_t[i], 676, 40, t, s, "purple", 13.2, 10.6))

    ny = yb + hb + 30
    b.append(note_line(760, ny, "Task Spec 版本化保证：长任务跨多个 Run 执行时，每个 Run 都能追溯当时依据的目标与验收条件",
                       colour="#64748B", size=12.5))
    return svg_doc(W, H, b)



# ============================================================== 16 desktop ui ==
def build_desktop_ui() -> str:
    W, H = 1520, 600
    b: list[str] = header(W, "桌面端工作台 · 八个视图与事件驱动刷新")

    ya = 56
    b.append(container(28, ya, 1444, block_h(2, 60, 10), "A", "八个视图 · Electron + React + React Query", "blue",
                       subtitle="每个视图对应一组 RPC 查询，Host 事件到达时按类型失效缓存"))
    views = [
        ("💬 对话 chat", "流式回答 · 计划确认 · 多会话"),
        ("📊 运行 runs", "事件时间线 · 用量 · 预算"),
        ("⏰ 自动化 automations", "once / interval / cron 管理"),
        ("🔐 审批 approvals", "待审批列表 · 作用域选择"),
        ("📦 交付物 artifacts", "文件下载 · 外链打开"),
        ("🖥 电脑 computer", "观察结果 · 会话状态"),
        ("🧠 记忆 memory", "核心记忆 · 活跃/归档 · 任务"),
        ("⚙️ 设置 settings", "模型 / MCP / 扩展 / 密钥"),
    ]
    cw = (1444 - 40 - 3 * 16) / 4
    rows_v = rows(ya + TOP, 2, 60, 10)
    for i, (t, s) in enumerate(views):
        r, c = divmod(i, 4)
        b.append(card(48 + c * (cw + 16), rows_v[r], cw, 60, t, s, "blue", 13.5, 10.8))

    yb = ya + block_h(2, 60, 10) + 26
    rows_b = rows(yb + TOP, 4, 40, 8)
    hb = block_h(4, 40, 8)
    b.append(container(28, yb, 820, hb, "B", "事件驱动的缓存失效", "amber",
                       subtitle="前端 rpc.on(method) 订阅广播，不轮询长任务状态"))
    events = [
        ("run.status", "失效 ['runs'] 列表，刷新运行页"),
        ("artifact.created", "失效 ['artifacts'] + toast + 系统通知"),
        ("approval.required", "审批视图角标 + 独立置顶审批窗"),
        ("agent.event", "对话页增量更新 assistant_delta / reasoning_delta"),
    ]
    for i, (t, s) in enumerate(events):
        b.append(card(48, rows_b[i], 780, 40, t, s, "amber", 13.2, 10.6))

    b.append(container(876, yb, 596, hb, "C", "交互与连接状态", "teal",
                       subtitle="命令面板与控制台式体验"))
    inter = [
        ("命令面板", "Ctrl+K 快速切换视图与操作"),
        ("Host 状态灯", "connecting / connected / offline"),
        ("断线重连", "1.5s 重连，顶部提示横幅"),
        ("审批置顶窗", "独立窗口，不阻塞主界面"),
    ]
    for i, (t, s) in enumerate(inter):
        b.append(card(896, rows_b[i], 556, 40, t, s, "teal", 13.2, 10.6))

    ny = yb + hb + 30
    b.append(note_line(760, ny, "RPC 客户端维护请求 ID、pending 与定时器；conversation.send / run.recover 超时 30 分钟，其余 30 秒",
                       colour="#64748B", size=12.5))
    return svg_doc(W, H, b)


# ============================================================== 17 rpc =========
def build_rpc() -> str:
    W, H = 1520, 580
    b: list[str] = header(W, "前后端通信 · WebSocket 上的 JSON-RPC 2.0")

    ya = 56
    b.append(container(28, ya, 1444, block_h(1, 104, 0), "A", "一次 rpc.call 的生命周期", "blue",
                       subtitle="同一连接承载请求/响应与服务端推送"))
    steps = [
        ("① 调用", "rpc.call(method, params)\nconnect() 复用或新建 socket"),
        ("② 等待就绪", "每 80ms 轮询直到 OPEN\n6 秒超时 → 无法连接 Host"),
        ("③ 发送请求", "{jsonrpc:'2.0', id,\nmethod, params}"),
        ("④ 匹配响应", "按 id 取 pending\n成功 resolve / 失败 RpcError"),
        ("⑤ 分发通知", "无 id 且有 method\n交给 rpc.on 的订阅者"),
    ]
    cw = (1444 - 40 - 4 * 20) / 5
    for i, (t, s) in enumerate(steps):
        x = 48 + i * (cw + 20)
        b.append(card(x, ya + TOP, cw, 104, t, s, "blue", 13.5, 10.8))
        if i < len(steps) - 1:
            b.append(arrow_right(x + cw, x + cw + 20, ya + TOP + 52))

    yb = ya + block_h(1, 104, 0) + 28
    b.append(arrow_down(760, ya + block_h(1, 104, 0), yb))
    rows_b = rows(yb + TOP, 4, 40, 8)
    hb = block_h(4, 40, 8)
    b.append(container(28, yb, 700, hb, "B", "两类消息", "purple", subtitle="请求/响应 vs 服务端通知"))
    kinds = [
        ("请求 / 响应", "带 id：conversation.send · run.recover · trace.get …"),
        ("服务端通知", "无 id：agent.event · approval.required/resolved · artifact.created"),
        ("超时策略", "conversation.send / run.recover 30 分钟，其余 30 秒"),
        ("错误模型", "RpcError(code, message, data) 直接抛给调用方"),
    ]
    for i, (t, s) in enumerate(kinds):
        b.append(card(48, rows_b[i], 660, 40, t, s, "purple", 13.2, 10.6))

    b.append(container(756, yb, 716, hb, "C", "断线与重连", "rose", subtitle="不留下永远悬挂的请求"))
    errs = [
        ("onclose", "status=offline，拒绝全部 pending，清定时器"),
        ("自动重连", "1.5 秒后 connect()，重连成功后恢复查询"),
        ("不重发", "旧连接上的请求不自动重放，由上层决定重试"),
        ("状态灯", "App 顶部横幅 + 侧栏 host-dot 显示连接状态"),
    ]
    for i, (t, s) in enumerate(errs):
        b.append(card(776, rows_b[i], 676, 40, t, s, "rose", 13.2, 10.6))

    ny = yb + hb + 32
    b.append(note_line(760, ny, "Host 侧 server/Hub 用同一个 WebSocket Hub 维护连接集合，向所有连接广播事件；HTTP 仅保留 /health、截图与交付物下载",
                       colour="#64748B", size=12.5))
    return svg_doc(W, H, b)


# ============================================================== 18 model client =
def build_model_client() -> str:
    W, H = 1520, 590
    b: list[str] = header(W, "模型客户端 · 三种协议、角色模型与流式用量")

    ya = 56
    b.append(container(28, ya, 1444, block_h(1, 96, 0), "A", "ModelClient 支持的三种协议", "blue",
                       subtitle="统一成同一份 ModelReply：content / reasoning / tool_calls / usage"))
    protos = [
        ("OpenAI Chat Completions", "SSE 流式；兼容 Qwen / DeepSeek 的\nreasoning_content 与缓存字段"),
        ("OpenAI Responses API", "api_style=responses\n适用于新式 Responses 端点"),
        ("Anthropic Messages", "thinking delta 流式\ntoken 缓存命中与写入统计"),
    ]
    pw = (1444 - 40 - 2 * 16) / 3
    for i, (t, s) in enumerate(protos):
        b.append(card(48 + i * (pw + 16), ya + TOP, pw, 96, t, s, "blue", 14, 11))

    yb = ya + block_h(1, 96, 0) + 26
    rows_b = rows(yb + TOP, 3, 64, 10)
    hb = block_h(3, 64, 10)
    b.append(container(28, yb, 640, hb, "B", "角色模型 · 可继承或单独配置", "purple",
                       subtitle="键：reflection / maintenance / summary / skill_learning"))
    roles = [
        ("主模型", "openai / qwen / deepseek / anthropic\nbase_url · api_key · model · temperature"),
        ("角色覆盖", "未配置的角色继承主模型配置，\n避免为每个辅助任务重复填写密钥"),
        ("安全校验", "model_settings.test 不会把已保存密钥\n发送给自定义端点，只做连通性验证"),
    ]
    for i, (t, s) in enumerate(roles):
        b.append(card(48, rows_b[i], 600, 64, t, s, "purple", 13.5, 10.8))

    b.append(container(692, yb, 780, block_h(4, 40, 8), "C", "流式解析与用量", "teal",
                       subtitle="模型回复统一进入 ModelReply，再决定是否执行工具"))
    flow = [
        ("流式增量", "assistant_delta / reasoning_delta 实时推送前端"),
        ("工具调用解析", "按 tool_call_id 聚合，参数 JSON 解析后进入执行门"),
        ("用量记录", "input / output / cache 写入 usage，参与预算三级判定"),
        ("辅助调用", "摘要/记忆反思/维护/Skill 学习分别记 auxiliary_model_completed"),
    ]
    rows_c = rows(yb + TOP, 4, 40, 8)
    for i, (t, s) in enumerate(flow):
        b.append(card(712, rows_c[i], 740, 40, t, s, "teal", 13.2, 10.6))

    ny = yb + max(hb, block_h(4, 40, 8)) + 32
    b.append(note_line(760, ny, "Token 估算器用于请求前预算（不替代真实用量）；真实 usage 回填后写入 Run 累计并触发 warning / finalizing / exceeded",
                       colour="#64748B", size=12.5))
    return svg_doc(W, H, b)


# ============================================================== 19 tool catalog =
def build_tool_catalog() -> str:
    W, H = 1520, 600
    b: list[str] = header(W, "工具激活 · tool_catalog 与按需可见工具")

    ya = 56
    b.append(container(28, ya, 1444, block_h(1, 104, 0), "A", "激活流程", "blue",
                       subtitle="核心工具常驻，其余工具由模型按需检索激活"))
    steps = [
        ("① 模型发起检索", "tool_catalog(query)\n例如 memory / http / automation"),
        ("② 匹配", "按名称与描述匹配\n每次最多激活 8 个"),
        ("③ 加入激活集合", "写入本轮 Run 的\nactivated_tools"),
        ("④ 进入工具声明", "下一轮模型请求带上\n新增工具 schema"),
        ("⑤ 持久化", "检查点保存激活集合\n恢复时沿用"),
    ]
    cw = (1444 - 40 - 4 * 20) / 5
    for i, (t, s) in enumerate(steps):
        x = 48 + i * (cw + 20)
        b.append(card(x, ya + TOP, cw, 104, t, s, "blue", 13.5, 10.8))
        if i < len(steps) - 1:
            b.append(arrow_right(x + cw, x + cw + 20, ya + TOP + 52))

    yb = ya + block_h(1, 104, 0) + 28
    b.append(arrow_down(760, ya + block_h(1, 104, 0), yb))
    rows_b = rows(yb + TOP, 3, 64, 10)
    hb = block_h(3, 64, 10)
    b.append(container(28, yb, 760, hb, "B", "模型能看到什么", "teal",
                       subtitle="可见性 = 核心工具 ∪ 已激活工具"))
    vis = [
        ("常驻核心", "read_file / list_files / write_file / shell / web_search /\nget_current_time / task_* / tool_catalog"),
        ("按需激活", "memory_* · wiki_* · evidence_* · automation_* · history_* /\nsession_search · http_request · artifact_publish · skill_*"),
        ("未激活时", "返回明确错误：Tool X is not active; call tool_catalog first\n模型据此先检索再调用"),
    ]
    for i, (t, s) in enumerate(vis):
        b.append(card(48, rows_b[i], 720, 64, t, s, "teal", 13.5, 10.8))

    b.append(container(816, yb, 656, block_h(4, 40, 8), "C", "边界与约束", "amber",
                       subtitle="激活不是绕过治理"))
    rules = [
        ("plan 模式", "白名单优先，未在 PLAN_ALLOWED_TOOLS 内仍拒绝"),
        ("benchmark 模式", "固定 4 个本地仓库工具，激活不生效"),
        ("MCP / 电脑", "同样需激活后才出现在工具声明中"),
        ("恢复", "run.recover 克隆 activated_tools，无需重新调研"),
    ]
    rows_c = rows(yb + TOP, 4, 40, 8)
    for i, (t, s) in enumerate(rules):
        b.append(card(836, rows_c[i], 616, 40, t, s, "amber", 13.2, 10.6))

    ny = yb + max(hb, block_h(4, 40, 8)) + 32
    b.append(note_line(760, ny, "动机：几十个工具一次性暴露既占上下文又干扰选择；按需激活可显著降低工具声明 token 与误选概率",
                       colour="#64748B", size=12.5))
    return svg_doc(W, H, b)


# ============================================================== 20 compression ==
def metric_card(x: float, y: float, w: float, h: float, num: str, title: str, threshold: str,
                lines: list[str], colour: str, *, body_size: float = 10.6) -> str:
    """White card with a tinted threshold pill band on top, numbered badge, title and bullet lines."""
    _, _, border, accent, tint, _ = PALETTE[colour]
    parts = [
        f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="14" fill="#FFFFFF" stroke="#E6ECF5" stroke-width="1.2" filter="url(#shadowCard)"/>',
        f'<rect x="{x + 12}" y="{y + 12}" width="{w - 24}" height="26" rx="13" fill="{tint}" stroke="{border}" stroke-width="1"/>',
        f'<text x="{x + w / 2}" y="{y + 29}" font-size="10.6" font-weight="700" fill="{accent}" text-anchor="middle">{esc(ellipsis("阈值  " + threshold, 10.6, w - 40))}</text>',
        f'<circle cx="{x + 25}" cy="{y + 61}" r="11" fill="{accent}"/>',
        f'<text x="{x + 25}" y="{y + 65}" font-size="11" font-weight="700" fill="#FFFFFF" text-anchor="middle">{esc(num)}</text>',
        f'<text x="{x + 43}" y="{y + 66}" font-size="14" font-weight="700" fill="#1F2937">{esc(ellipsis(title, 14, w - 56))}</text>',
    ]
    sy = y + 88
    line_h = body_size + 4.4
    max_lines = max(1, int((y + h - 8 - sy) // line_h) + 1)
    out_lines: list[str] = []
    for raw in lines:
        wrapped = wrap("· " + raw, body_size, w - 30)
        for idx, piece in enumerate(wrapped):
            out_lines.append(piece if idx == 0 else "  " + piece)
    for i, line in enumerate(out_lines[:max_lines]):
        parts.append(
            f'<text x="{x + 16}" y="{sy + i * line_h:.1f}" font-size="{body_size}" fill="#64748B">{esc(line)}</text>'
        )
    return "\n".join(parts)


def formula_box(x: float, y: float, w: float, h: float, title: str, sub: str, colour: str) -> str:
    _, _, border, accent, tint, _ = PALETTE[colour]
    parts = [
        f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="12" fill="{tint}" stroke="{border}" stroke-width="1.2"/>',
        f'<text x="{x + w / 2}" y="{y + 19}" font-size="12.2" font-weight="700" fill="{accent}" text-anchor="middle">{esc(title)}</text>',
    ]
    if sub:
        parts.append(
            f'<text x="{x + w / 2}" y="{y + 36}" font-size="10.2" fill="#5B6B82" text-anchor="middle">{esc(ellipsis(sub, 10.2, w - 16))}</text>'
        )
    return "\n".join(parts)


def build_compression() -> str:
    W, H = 1520, 1030
    b: list[str] = header(W, "上下文压缩 · 四道闸门（阈值与不变量）")

    # ---- A: 预算推导链 ------------------------------------------------------
    ya = 56
    chain_h = TOP + 46 + 16
    b.append(container(28, ya, 1444, chain_h, "0", "预算推导链 · 先算阈值再决定压缩", "cyan",
                       subtitle="window → max_input → working_input → available → per_tool_chars"))
    chain = [
        ("window", "qwen 131072 · claude 200000 · 默认 64000"),
        ("max_input", "max(8192, min(window-8192, 0.78·window))"),
        ("working_input", "max(4096, int(max_input * 0.86))"),
        ("available", "step 路径：working_input − tool_schema_tokens"),
        ("per_tool_chars", "min(16000, max(1000, int(available·0.4)·3))"),
    ]
    bw = (1444 - 40 - 4 * 22) / 5
    for i, (t, s) in enumerate(chain):
        x = 48 + i * (bw + 22)
        b.append(formula_box(x, ya + TOP, bw, 46, t, s, "cyan"))
        if i < len(chain) - 1:
            b.append(arrow_right(x + bw, x + bw + 22, ya + TOP + 23, "#B6C4D8"))

    # ---- B: 四道闸门 --------------------------------------------------------
    yb = ya + chain_h + 24
    gate_h = 172
    b.append(container(28, yb, 1444, TOP + gate_h + 16, "A", "四道闸门 · 按顺序执行，通过即停止后续压缩", "blue",
                       subtitle="每步模型请求前都会调用 prepare_step 重算；prepare 为会话首轮组装"))

    gates = [
        ("1", "工具结果截断", "len(tool 结果) > per_tool_chars", [
            "保留首尾各 limit//2 字符",
            "插入 [tool output compacted: N characters]",
            "只改模型视图，原始消息与证据不变",
            "触发后 stage = tool_results",
        ], "blue"),
        ("2", "滚动摘要旧前缀", "count > available（首轮 working_input）", [
            "保留近期 max(1024, available // 2)",
            "对旧前缀做摘要；失败或校验不过 → 回退截取",
            "source > 24000 → 首尾各 12000 再摘要",
            "写入 kv 与系统提示 Run context summary",
            "触发后 stage = step_summary",
        ], "purple"),
        ("3", "丢弃最早轮次", "while count > working_input（仅 prepare）", [
            "以 user 轮次为边界删除最早消息",
            "绝不拆散 assistant tool_call 与 tool 结果",
            "至少保留 system + 最近一轮",
            "prepare 路径的 stage = summary_then_history",
        ], "amber"),
        ("4", "上限校验", "total > max_input → ValueError", [
            "total = 估算(messages) + tool_schema_tokens",
            "抛错：prepared / step context exceeds input budget",
            "绝不静默超窗；Run 以失败结束",
            "通过后才发送模型请求",
        ], "rose"),
    ]
    gw = (1444 - 40 - 3 * 16) / 4
    for i, (num, title, thr, lines, col) in enumerate(gates):
        x = 48 + i * (gw + 16)
        b.append(metric_card(x, yb + TOP, gw, gate_h, num, title, thr, lines, col))
        if i < len(gates) - 1:
            b.append(arrow_right(x + gw, x + gw + 16, yb + TOP + 86, "#B6C4D8"))

    # ---- C: 阈值与公式 ------------------------------------------------------
    yc = yb + TOP + gate_h + 16 + 24
    table_rows = [
        ("上下文窗口 window", "qwen 131072 · claude 200000 · gpt-4.1/gpt-5 128000 · deepseek 64000（默认 64000）"),
        ("输入上限 max_input", "max(8192, min(window - 8192, int(window * 0.78)))；为输出与估算误差留余量"),
        ("工作预算 working_input", "max(4096, int(max_input * 0.86))；step 路径再扣 tool_schema_tokens"),
        ("工具结果 per_tool_chars", "step：min(16000, max(1000, int(available * 0.4) * 3))"),
        ("首轮 prepare 口径", "tool_result_budget = max(2048, working * 0.25)；per_tool = min(16000, max(4000, budget * 3))"),
        ("近期保留 keep", "step：max(1024, available // 2)；prepare：max(4096, working_input // 2)"),
        ("摘要长度与校验", "非空 · ≤24000 字符 · 与来源共享 ≥2 字符词项；失败回退：前缀 + 首尾各 6000（≤18000）"),
        ("摘要回写与截断", "step 取尾部 min(12000, max(1000, available * 2)) 字符；prepare 写 kv conversation_summary:{id}"),
    ]
    tb_h = 46
    tb_gap = 8
    table_h = block_h(len(table_rows), tb_h, tb_gap)
    b.append(container(28, yc, 760, table_h, "B", "阈值与公式 · ContextManager", "teal",
                       subtitle="全部为源码中的实际常量与表达式"))
    rows_t = rows(yc + TOP, len(table_rows), tb_h, tb_gap)
    for i, (t, s2) in enumerate(table_rows):
        b.append(card(48, rows_t[i], 720, tb_h, t, s2, "teal", 13.0, 10.2))

    # ---- D: 不变量 ----------------------------------------------------------
    inv = [
        ("原文不改写", "历史消息与 evidence 保持原文；每步只构造 normalized 视图用于本次模型请求"),
        ("配对不拆散", "assistant tool_call 与对应 tool 结果永远成对：_suffix_start 跳过开头 role=tool；_drop_first_round 按 user 边界删"),
        ("摘要必须先校验", "非空 · ≤24000 字符 · 与来源有词项重叠；任一不满足即回退到截取式摘要，不写空摘要"),
        ("超上限即报错", "total > max_input 抛 ValueError（prepare 与 prepare_step 两条路径一致），绝不静默截断"),
        ("每步可观测", "context_prepared 记录 compaction_stage、预算分项、前后工具 token、dropped_messages"),
        ("阶段单调", "none → tool_results → step_summary；prepare 首轮为 none → summary_then_history"),
    ]
    iv_h = 64
    iv_gap = 8
    iv_block = block_h(len(inv), iv_h, iv_gap)
    b.append(container(812, yc, 660, iv_block, "C", "不变量 · 压缩不得破坏的东西", "purple",
                       subtitle="每组都有对应测试与事件字段可核对"))
    rows_i = rows(yc + TOP, len(inv), iv_h, iv_gap)
    for i, (t, s2) in enumerate(inv):
        b.append(card(832, rows_i[i], 620, iv_h, t, s2, "purple", 13.0, 10.2))

    # ---- bottom notes -------------------------------------------------------
    bottom = max(table_h, iv_block) + yc
    b.append(note_line(760, bottom + 30, "Token 估算：count_text = max(1, ASCII//4 + 非ASCII + 4)；每条消息 +6 + reasoning + tool_calls JSON；整组 +8（仅估算，不替代真实 usage）",
                       colour="#64748B", size=12.2))
    b.append(note_line(760, bottom + 56, "两条入口：prepare（会话首轮，可 _drop_first_round）｜ prepare_step（每步模型调用，available = working_input − tool_schema_tokens，不做丢弃轮次）",
                       colour="#94A3B8", size=11.8))
    return svg_doc(W, H, b)


# ============================================================== 21 memory storage
def build_memory_storage() -> str:
    W, H = 1520, 610
    b: list[str] = header(W, "记忆存储 · Markdown 持久源与 SQLite 投影")

    ya = 56
    b.append(container(28, ya, 1444, block_h(1, 100, 0), "A", "双存储", "blue",
                       subtitle="Markdown 是可重建的事实来源，SQLite 是查询投影"))
    stores = [
        ("Markdown 持久源", "memory/<id>.md（YAML front matter）\nCORE.md 核心记忆 · 原子写 tmp→os.replace"),
        ("SQLite 投影", "memories · memories_fts · memory_vectors\n启动时 rebuild 只索引 active 且有 review 的记录"),
        ("安全校验", "文件名 32 位 hex · 拒绝符号链接 · 单文件 ≤ 512KB\nfront matter 的 id 必须与文件名一致"),
    ]
    sw = (1444 - 40 - 2 * 16) / 3
    for i, (t, s) in enumerate(stores):
        b.append(card(48 + i * (sw + 16), ya + TOP, sw, 100, t, s, "blue", 14, 11))

    yb = ya + block_h(1, 100, 0) + 26
    rows_b = rows(yb + TOP, 4, 40, 8)
    hb = block_h(4, 40, 8)
    b.append(container(28, yb, 700, hb, "B", "写入与一致性", "amber", subtitle="每次变更同步索引"))
    wr = [
        ("创建", "memory.create → candidate + risk_flags，不进入上下文"),
        ("审核通过", "memory.approve → active，旧记录转 superseded"),
        ("索引同步", "sync() 更新 FTS；向量按 model + content_hash 增量补算"),
        ("容量维护", "active > 50 → 维护模型按保留分数 archive/defer"),
    ]
    for i, (t, s) in enumerate(wr):
        b.append(card(48, rows_b[i], 660, 40, t, s, "amber", 13.2, 10.6))

    b.append(container(756, yb, 716, hb, "C", "重建与降级", "teal", subtitle="SSD/服务异常也不阻断 Run"))
    rb = [
        ("启动重建", "rebuild() 清空并重建 FTS，清理失效向量"),
        ("嵌入不可用", "只走 FTS5 bm25；短中文词走 LIKE 兜底"),
        ("向量新鲜度", "内容 sha256 未变且模型一致则跳过重算"),
        ("文件防护", "路径越界、符号链接、超大文件一律拒绝读取"),
    ]
    for i, (t, s) in enumerate(rb):
        b.append(card(776, rows_b[i], 676, 40, t, s, "teal", 13.2, 10.6))

    ny = yb + hb + 32
    b.append(note_line(760, ny, "数据目录：backend-java/.ovi-agent-java/memory/*.md 与 CORE.md；SQLite 位于同目录，可整体由 Markdown 重建",
                       colour="#64748B", size=12.5))
    return svg_doc(W, H, b)


# ============================================================== 22 security ====
def build_security() -> str:
    W, H = 1520, 610
    b: list[str] = header(W, "安全纵深 · 审批、沙箱、密钥与内容治理")

    ya = 56
    b.append(container(28, ya, 1444, block_h(1, 100, 0), "A", "四层纵深", "rose",
                       subtitle="每层独立生效，不依赖上一层兜底"))
    layers = [
        ("① 审批门", "决定「是否允许这次调用」\n作用域 + HMAC 绑定完整参数", "amber"),
        ("② 沙箱", "限定「能触达什么」\n路径 / 环境变量 / Seatbelt", "blue"),
        ("③ 密钥与凭据", "Keychain / DPAPI 托管\n不落明文、不回传前端", "purple"),
        ("④ 内容与注入", "外部文本视为数据\n扫描预标记 + 人工五检", "teal"),
    ]
    lw = (1444 - 40 - 3 * 16) / 4
    for i, (t, s, col) in enumerate(layers):
        b.append(card(48 + i * (lw + 16), ya + TOP, lw, 100, t, s, col, 14, 11))

    yb = ya + block_h(1, 100, 0) + 26
    rows_b = rows(yb + TOP, 4, 40, 8)
    hb = block_h(4, 40, 8)
    b.append(container(28, yb, 880, hb, "B", "关键实现", "amber", subtitle="每条边界都有代码与测试对应"))
    impl = [
        ("审批", "无规则=待审批；run > conversation > global；OS 密钥不可用只允许 once"),
        ("密钥", "macOS Keychain / Windows DPAPI；不支持平台要求环境变量；测试不回传密钥"),
        ("沙箱", "resolve 折叠 .. 与符号链接；env 仅白名单；非 macOS 需隔离即拒绝"),
        ("注入", "scan_knowledge 正则扫描密钥与注入模式，命中不允许审核通过"),
    ]
    for i, (t, s) in enumerate(impl):
        b.append(card(48, rows_b[i], 840, 40, t, s, "amber", 13.2, 10.6))

    b.append(container(936, yb, 536, hb, "C", "Seatbelt profile 要点", "purple",
                       subtitle="macOS sandbox-exec"))
    sb = [
        ("默认拒绝", "(deny default)"),
        ("必要放行", "(allow process* / sysctl-read / mach-lookup)"),
        ("只读路径", "/System · /usr · /Library + workspace"),
        ("写与网络", "workspace 可写；network 按策略允许"),
    ]
    for i, (t, s) in enumerate(sb):
        b.append(card(956, rows_b[i], 496, 40, t, s, "purple", 13.2, 10.6))

    ny = yb + hb + 32
    b.append(note_line(760, ny, "SSRF：http_request 解析目标 IP 拒绝私网/回环/保留地址，并在重定向时复检；MCP 可配域名白名单",
                       colour="#64748B", size=12.5))
    return svg_doc(W, H, b)


# ============================================================== 23 rsi engines =
def build_rsi_engines() -> str:
    W, H = 1520, 590
    b: list[str] = header(W, "RSI 评估引擎 · fixture / runtime / docker 与数据集重建")

    ya = 56
    b.append(container(28, ya, 1444, block_h(1, 110, 0), "A", "三档执行引擎", "purple",
                       subtitle="按保真度与成本递进，由 Suite.engine 指定"))
    engines = [
        ("fixture", "内存 World，极快\n适合快速验证编辑是否有效\n可带 recordings 回放模型消息"),
        ("runtime", "临时工作区 + 受限执行器\n真实工具调用但隔离在工作区\nskill_dataset 默认重建为该引擎"),
        ("docker", "ovi-agent:rsi 容器\n--network=none --read-only\n--user 10001 tmpfs /tmp 96m"),
    ]
    ew = (1444 - 40 - 2 * 16) / 3
    for i, (t, s) in enumerate(engines):
        b.append(card(48 + i * (ew + 16), ya + TOP, ew, 110, t, s, "purple", 14.5, 11.2))

    yb = ya + block_h(1, 110, 0) + 28
    rows_b = rows(yb + TOP, 4, 40, 8)
    hb = block_h(4, 40, 8)
    b.append(container(28, yb, 700, hb, "B", "数据集重建", "blue", subtitle="从真实 Run 事件还原可重放 Case"))
    ds = [
        ("来源", "completed 且非 plan 的 Run，提取工具步骤与结果"),
        ("Case", "记录任务、工具序列、期望产物与 fingerprint"),
        ("防泄漏", "skill_cases 表记录已暴露样本，holdout 拒绝复用"),
        ("默认参数", "runtime 引擎 · rounds 2 · repeats 2 · max_steps 10"),
    ]
    for i, (t, s) in enumerate(ds):
        b.append(card(48, rows_b[i], 660, 40, t, s, "blue", 13.2, 10.6))

    b.append(container(756, yb, 716, hb, "C", "评测流水线", "teal", subtitle="与文档第 14 节一一对应"))
    pipe = [
        ("dev 集", "最多 3 轮单点编辑 A/B，通过才接受"),
        ("冻结 winner", "回归集对照 incumbent，禁止再改"),
        ("holdout 集", "≥8 题 · 每题重复 ≥2 · 统计检验"),
        ("发布", "消融与 Shapley → 人工 review → 安装/回滚"),
    ]
    for i, (t, s) in enumerate(pipe):
        b.append(card(776, rows_b[i], 676, 40, t, s, "teal", 13.2, 10.6))

    ny = yb + hb + 32
    b.append(note_line(760, ny, "容器只通过 stdin/stdout 交换模型消息，不挂载宿主目录；失败或超时会强制 docker rm -f 清理",
                       colour="#64748B", size=12.5))
    return svg_doc(W, H, b)


# ============================================================== 24 deployment ==
def build_deployment() -> str:
    W, H = 1520, 620
    b: list[str] = header(W, "部署与评测 · 本地开发、Compose 与一次性容器")

    ya = 56
    b.append(container(28, ya, 1444, block_h(1, 110, 0), "A", "四种运行形态", "blue",
                       subtitle="同一套 Spring Boot jar，按入口区分"))
    forms = [
        ("本地开发", "mvn -pl backend-java spring-boot:run\n127.0.0.1:8765\ndesktop: vite + electron:dev"),
        ("Docker Compose", "compose.yaml 单服务\n命名卷 ovi-agent-data\n健康检查 /health"),
        ("基准评测容器", "ovi-agent:benchmark\nSWE-bench Verified / FeatureBench\n每题一次性容器"),
        ("RSI 评测容器", "ovi-agent:rsi\n无网络只读 + tmpfs\n仅 stdio 交换模型消息"),
    ]
    fw = (1444 - 40 - 3 * 16) / 4
    for i, (t, s) in enumerate(forms):
        b.append(card(48 + i * (fw + 16), ya + TOP, fw, 110, t, s, "blue", 13.5, 10.8))

    yb = ya + block_h(1, 110, 0) + 26
    rows_b = rows(yb + TOP, 4, 40, 8)
    hb = block_h(4, 40, 8)
    b.append(container(28, yb, 700, hb, "B", "基准容器细节", "amber", subtitle="防止搜答案或绕过工具限制"))
    bench = [
        ("容器参数", "--rm -i --cap-drop ALL\nOVI_AGENT_BENCHMARK_CONTAINER=true"),
        ("工具锁定", "仅 read_file / list_files / write_file / shell"),
        ("结果回传", "stdout 最后一行 OVI_AGENT_BENCH_RESULT={json}"),
        ("镜像来源", "SWE-bench 用 row.image_name；FeatureBench 校验 /root/my_repo"),
    ]
    for i, (t, s) in enumerate(bench):
        b.append(card(48, rows_b[i], 660, 40, t, s, "amber", 13.2, 10.6))

    b.append(container(756, yb, 716, hb, "C", "运行目录与持久化", "teal", subtitle="默认值可在配置中覆盖"))
    dirs = [
        ("数据目录", "backend-java/.ovi-agent-java：DB、settings、secrets、memory、skills"),
        ("工作区", "backend-java/workspace：Agent 可读写范围"),
        ("产物", "artifacts · screenshots 存于数据目录，按需下载"),
        ("环境变量", "OVI_AGENT_DATA_DIR / OVI_AGENT_WORKSPACE_DIR 可重定向"),
    ]
    for i, (t, s) in enumerate(dirs):
        b.append(card(776, rows_b[i], 676, 40, t, s, "teal", 13.2, 10.6))

    ny = yb + hb + 32
    b.append(note_line(760, ny, "启动脚本 scripts/start.sh 构建并运行后端；容器入口 java -jar /app/ovi-agent-host.jar",
                       colour="#64748B", size=12.5))
    return svg_doc(W, H, b)


# ============================================================ 25 beginner-01 ====
def build_beginner_map() -> str:
    W, H = 1520, 700
    b: list[str] = header(W, "新手导览 · 系统全景与最小词汇表")

    ya = 56
    b.append(container(28, ya, 1444, block_h(1, 84, 0), "A", "先记住这张图：用户说一句话，系统里发生了什么", "blue",
                       subtitle="从左到右、从上到下，就是一次请求的生命周期"))
    flow = [
        ("① 用户输入", "在桌面端输入一句话\n（对话页输入框）"),
        ("② 前端发 RPC", "WebSocket 发 JSON-RPC\nconversation.send"),
        ("③ Host 建 Run", "写消息、建 Run 记录\n状态 pending → running"),
        ("④ Agent Loop", "预算 → 上下文 → 检查点\n→ 模型 → 工具"),
        ("⑤ 结果回前端", "流式 token + 事件广播\n对话页实时刷新"),
    ]
    fw = (1444 - 40 - 4 * 20) / 5
    for i, (t, s) in enumerate(flow):
        x = 48 + i * (fw + 20)
        b.append(card(x, ya + TOP, fw, 84, t, s, "blue", 13.5, 10.8))
        if i < len(flow) - 1:
            b.append(arrow_right(x + fw, x + fw + 20, ya + TOP + 42))

    yb = ya + block_h(1, 84, 0) + 28
    b.append(arrow_down(760, ya + block_h(1, 84, 0), yb))
    hb = block_h(8, 30, 5)
    rows_b = rows(yb + TOP, 4, 60, 10)
    b.append(container(28, yb, 700, hb, "B", "两个进程，一个数据库", "teal",
                       subtitle="先弄清它们各自的角色"))
    proc = [
        ("桌面端 desktop/", "Electron + React：你看到的界面，只负责展示和发请求"),
        ("Host backend-java/", "Spring Boot：真正干活的进程，执行循环、工具、审批都在这里"),
        ("SQLite 数据库", "backend-java/.ovi-agent-java/ovi-agent-java.db：唯一的事实来源"),
        ("工作区 workspace/", "Agent 唯一能读写文件的目录（沙箱边界）"),
    ]
    for i, (t, s) in enumerate(proc):
        b.append(card(48, rows_b[i], 660, 60, t, s, "teal", 13.2, 10.6))

    b.append(container(756, yb, 716, hb, "C", "最容易混淆的 8 个词（先记住一句话版本）", "amber",
                       subtitle="后面每一章都会展开讲"))
    rows_c = rows(yb + TOP, 8, 30, 5)
    words = [
        ("Run", "一次完整的「用户请求 → 模型多轮 → 最终回答」执行记录"),
        ("Tool Call", "模型说「我要调用 list_files」，Host 决定能不能执行"),
        ("Checkpoint", "执行到某一步时的状态快照，用来中断后恢复"),
        ("Approval", "敏感操作（写文件、执行命令）执行前要你点「允许」"),
        ("Context / 上下文", "这一次发给模型的全部文字：系统提示 + 记忆 + 历史"),
        ("Memory / 记忆", "跨会话保存、经你审核后才会被用到的长期事实"),
        ("MCP", "一种标准协议，让外部工具服务接入（像给 Agent 装插件）"),
        ("RSI", "让 Skill 通过 A/B 评测自动改进的机制，但发布必须人审"),
    ]
    for i, (t, s) in enumerate(words):
        b.append(card(776, rows_c[i], 676, 30, t, s, "amber", 12.4, 10.0))

    ny = yb + hb + 32
    b.append(note_line(760, ny, "记住一句话：模型只负责「提议」，Host 负责「决策与执行」——所有权限、预算、沙箱都在 Host 侧",
                       colour="#64748B", size=12.5))
    b.append(note_line(760, ny + 26, "本文档所有图都是同一套配色：蓝=桌面端/入口 · 绿=Host 编排 · 紫=执行内核 · 橙=治理层 · 青=存储 · 红=外部资源",
                       colour="#94A3B8", size=12))
    return svg_doc(W, H, b)


# ============================================================ 26 beginner-02 ====
def build_beginner_start() -> str:
    W, H = 1520, 780
    b: list[str] = header(W, "启动与配置 · 从零把项目跑起来")

    ya = 56
    b.append(container(28, ya, 1444, block_h(1, 96, 0), "A", "本地启动三步走（新手照做即可）", "blue",
                       subtitle="本机只保留代码和文档，构建/运行在服务器或 Docker 里做"))
    steps = [
        ("① 构建", "cd backend-java\nmvn -B test\nmvn -B package"),
        ("② 配模型", "设置环境变量：\nOVI_AGENT_PROVIDER / MODEL\nBASE_URL / API_KEY"),
        ("③ 启动", "java -jar target/ovi-agent-host.jar\n默认 127.0.0.1:8765\n浏览器打开 http://127.0.0.1:8765"),
    ]
    sw = (1444 - 40 - 2 * 20) / 3
    for i, (t, s) in enumerate(steps):
        x = 48 + i * (sw + 20)
        b.append(card(x, ya + TOP, sw, 96, t, s, "blue", 14, 11))
        if i < 2:
            b.append(arrow_right(x + sw, x + sw + 20, ya + TOP + 48))

    yb = ya + block_h(1, 96, 0) + 28
    b.append(arrow_down(760, ya + block_h(1, 96, 0), yb))
    rows_b = rows(yb + TOP, 8, 38, 6)
    hb = block_h(8, 38, 6)
    b.append(container(28, yb, 760, hb, "B", "配置从哪来？优先级从高到低", "amber",
                       subtitle="桌面端设置页 > 环境变量 > application.yml 默认值"))
    cfg = [
        ("桌面端「设置」页", "model_settings.update 保存 provider / model / base_url / api_key"),
        ("环境变量 OVI_AGENT_*", "OVI_AGENT_PROVIDER、OVI_AGENT_MODEL、OVI_AGENT_BASE_URL …"),
        ("application.yml 默认值", "随 jar 打包的默认配置，兜底用"),
        ("API Key 存哪", "macOS Keychain / Windows DPAPI / 环境变量，绝不写入 SQLite"),
        ("数据目录", "OVI_AGENT_DATA_DIR 可覆盖，默认 backend-java/.ovi-agent-java"),
    ]
    for i, (t, s) in enumerate(cfg):
        b.append(card(48, rows_b[i], 720, 38, t, s, "amber", 13.0, 10.5))

    b.append(container(816, yb, 656, hb, "C", "关键环境变量一览（最常用的 8 个）", "teal",
                       subtitle="完整清单见 application.yml"))
    envs = [
        ("OVI_AGENT_PROVIDER", "openai / qwen / deepseek / anthropic"),
        ("OVI_AGENT_MODEL", "模型名，如 qwen4-35b-a3b"),
        ("OVI_AGENT_BASE_URL", "OpenAI 兼容网关地址，形如 http://host:port/v1"),
        ("OVI_AGENT_<PROVIDER>_API_KEY", "如 OVI_AGENT_QWEN_API_KEY（Linux 容器用这个）"),
        ("OVI_AGENT_PORT / HOST", "默认 8765 / 127.0.0.1"),
        ("OVI_AGENT_DATA_DIR", "数据目录（DB、记忆、产物、技能）"),
        ("OVI_AGENT_WORKSPACE_DIR", "工作区（Agent 可读写范围）"),
        ("OVI_AGENT_WEB_DIR", "内置前端静态目录（Docker 镜像用）"),
    ]
    for i, (t, s) in enumerate(envs):
        b.append(card(836, rows_b[i], 616, 38, t, s, "teal", 12.4, 10.0))

    ny = yb + hb + 30
    b.append(note_line(760, ny, "验证是否成功：curl http://127.0.0.1:8765/health 返回 {\"status\":\"ok\",\"provider\":...,\"model\":...}",
                       colour="#64748B", size=12.5))
    b.append(note_line(760, ny + 26, "模型连通性测试：model_settings.test（不会把已保存的 Key 发给自定义地址；自定义网关请单独传入 api_key）",
                       colour="#94A3B8", size=12))
    return svg_doc(W, H, b)


# ============================================================ 27 beginner-03 ====
def build_beginner_flow() -> str:
    W, H = 1520, 760
    b: list[str] = header(W, "首次对话 · 一条消息的完整旅程（带字段级解释）")

    ya = 56
    b.append(container(28, ya, 1444, block_h(1, 80, 0), "A", "前端视角：用户点了「发送」之后", "blue",
                       subtitle="rpc.ts 维护请求 ID 与 pending；同一连接接收事件推送"))
    steps = [
        ("① 输入", "textarea 内容\n+ 选择执行/计划模式"),
        ("② rpc.call", "conversation.send\n{conversation_id, content, mode}"),
        ("③ 等响应", "长任务超时 30 分钟\n期间流式 delta 实时渲染"),
        ("④ 事件刷新", "agent.event 到达\nReact Query 缓存失效重拉"),
        ("⑤ 看到结果", "回答文本 + 工具调用卡片\n+ 用量与预算"),
    ]
    fw = (1444 - 40 - 4 * 20) / 5
    for i, (t, s) in enumerate(steps):
        x = 48 + i * (fw + 20)
        b.append(card(x, ya + TOP, fw, 80, t, s, "blue", 13.2, 10.6))
        if i < 4:
            b.append(arrow_right(x + fw, x + fw + 20, ya + TOP + 40))

    yb = ya + block_h(1, 80, 0) + 28
    b.append(arrow_down(760, ya + block_h(1, 80, 0), yb))
    rows_b = rows(yb + TOP, 4, 44, 8)
    hb = block_h(4, 44, 8)
    b.append(container(28, yb, 760, hb, "B", "Host 视角：conversation.send 里依次做了什么", "teal",
                       subtitle="这是理解整个项目最重要的一条链路"))
    host = [
        ("1. 校验与落库", "required(conversation_id/content) → 写入 messages(role=user)"),
        ("2. 建 Run", "runs 表新增一行：status=pending，记录 user_message"),
        ("3. 提交执行", "线程池提交 executeRun，状态 running，发 agent_started 事件"),
        ("4. 组装上下文", "system prompt + 记忆/Wiki/任务/Skill 目录 + 历史 → prepare"),
    ]
    for i, (t, s) in enumerate(host):
        b.append(card(48, rows_b[i], 720, 44, t, s, "teal", 13.2, 10.6))

    b.append(container(816, yb, 656, hb, "C", "返回给前端的结果长什么样", "purple",
                       subtitle="conversation.send 的 result 字段"))
    res = [
        ("conversation_id", "会话 ID（后续继续对话要用）"),
        ("content", "模型最终回答文本（null 表示还没产出）"),
        ("run", "本次 Run 记录：id / status / stop_reason / 用量…"),
        ("result", "完整执行结果：final_message / usage / events 等"),
    ]
    for i, (t, s) in enumerate(res):
        b.append(card(836, rows_b[i], 616, 44, t, s, "purple", 13.2, 10.6))

    yc = yb + hb + 28
    b.append(container(28, yc, 1444, block_h(1, 70, 0), "D", "模型调用这一步：三种协议统一成一个 ModelReply", "rose",
                       subtitle="content + reasoning + tool_calls + usage"))
    protos = [
        ("OpenAI Chat Completions", "/chat/completions，SSE 流式；qwen/deepseek 的 reasoning_content"),
        ("OpenAI Responses", "api_style=responses 时走 /responses"),
        ("Anthropic Messages", "/messages，system 顶层字段 + tool_use/tool_result 块"),
    ]
    pw = (1444 - 40 - 2 * 20) / 3
    for i, (t, s) in enumerate(protos):
        x = 48 + i * (pw + 20)
        b.append(card(x, yc + TOP, pw, 70, t, s, "rose", 13.2, 10.6))

    ny = yc + block_h(1, 70, 0) + 30
    b.append(note_line(760, ny, "如果模型返回了 tool_calls：逐个执行 → 结果作为 tool 消息写回 → 进入下一轮循环（详见 4.1 与 7.2）",
                       colour="#64748B", size=12.5))
    return svg_doc(W, H, b)


# ============================================================ 28 beginner-04 ====
def build_beginner_tables() -> str:
    W, H = 1520, 860
    b: list[str] = header(W, "数据模型 · SQLite 的 21 张表（schema v6）与 2 张辅助表")

    ya = 56
    rows_a = rows(ya + TOP, 5, 40, 8)
    ha = block_h(5, 40, 8)
    b.append(container(28, ya, 700, ha, "A", "会话与执行（最核心的 5 张）", "blue",
                       subtitle="对话、消息、运行、事件、检查点"))
    core = [
        ("conversations", "会话：id / title / created_at / updated_at"),
        ("messages", "消息：role(user/assistant/tool) / content / tool_calls_json"),
        ("runs", "一次执行：status / stop_reason / error / user_message"),
        ("events", "事件流：sequence / type / data_json（Trace 的事实来源）"),
        ("checkpoints", "检查点：run_id 主键，data_json 保存恢复所需状态"),
    ]
    for i, (t, s) in enumerate(core):
        b.append(card(48, rows_a[i], 660, 40, t, s, "blue", 12.8, 10.4))

    b.append(container(756, ya, 716, ha, "B", "记忆、知识与任务（5 张）", "teal",
                       subtitle="全部采用「候选 → 审核 → 生效」"))
    know = [
        ("memories", "长期记忆：id / data_json / status（candidate/active/…）"),
        ("memories_fts", "FTS5 trigram 全文索引（检索用，可重建）"),
        ("memory_vectors", "可选向量索引（嵌入模型开启后使用）"),
        ("wiki_entries", "项目 Wiki：来源、版本、审核状态"),
        ("tasks", "任务：Spec（目标/约束/验收）、步骤、spec_revision"),
    ]
    for i, (t, s) in enumerate(know):
        b.append(card(776, rows_a[i], 676, 40, t, s, "teal", 12.8, 10.4))

    yb = ya + ha + 28
    b.append(arrow_down(760, ya + ha, yb))
    rows_b = rows(yb + TOP, 6, 38, 6)
    hb = block_h(6, 38, 6)
    b.append(container(28, yb, 700, hb, "C", "治理与安全（6 张）", "amber",
                       subtitle="审批、权限、证据、产物、自动化"))
    gov = [
        ("approvals", "审批单：tool_name / arguments / status / resolution_scope"),
        ("permission_rules", "持久授权规则：作用域 + HMAC 绑定完整参数"),
        ("evidence", "工具结果原文 + content_sha256（核对依据）"),
        ("artifacts", "交付物元数据：filename / mime_type / sha256"),
        ("automations / automation_occurrences", "定时任务 + 幂等认领记录（唯一键去重）"),
    ]
    for i, (t, s) in enumerate(gov):
        b.append(card(48, rows_b[i], 660, 38, t, s, "amber", 12.6, 10.2))

    b.append(container(756, yb, 716, hb, "D", "Skill 自进化 + 辅助表（6 张）", "purple",
                       subtitle="RSI 实验链路与键值配置"))
    skill = [
        ("skill_candidates", "Skill 候选：来源 Run、步骤签名、状态 observing/ready/…"),
        ("skill_versions", "Skill 历史版本（可恢复，恢复即生成新版本号）"),
        ("skill_experiments", "RSI 实验：suite、阶段、parent/winner 版本"),
        ("skill_cases", "从真实 Run 重建的可重放评测用例（防泄漏）"),
        ("kv", "键值存储：model_settings、mcp 配置、会话摘要等"),
        ("schema_migrations", "迁移记录（当前 user_version=6）"),
    ]
    for i, (t, s) in enumerate(skill):
        b.append(card(776, rows_b[i], 676, 38, t, s, "purple", 12.6, 10.2))

    ny = yb + hb + 30
    b.append(note_line(760, ny, "另有 2 张 FTS 辅助表（messages_fts / memories_fts）与 1 张向量表；数据库升级前会用 VACUUM INTO 自动备份",
                       colour="#64748B", size=12.5))
    b.append(note_line(760, ny + 26, "SQLite 用 WAL 模式 + 每次操作独立连接 + busy_timeout=15000，跨线程写入用 BEGIN IMMEDIATE 事务",
                       colour="#94A3B8", size=12))
    return svg_doc(W, H, b)


# ============================================================ 29 beginner-05 ====
def build_beginner_rpc() -> str:
    W, H = 1520, 1120
    b: list[str] = header(W, "RPC 地图 · 70 个 JSON-RPC 方法按功能分组")

    groups = [
        ("系统与模型", "blue", ["system.info", "system.restart", "model_settings.get", "model_settings.update", "model_settings.test"]),
        ("会话", "teal", ["conversation.list", "conversation.get", "conversation.search", "conversation.create",
                        "conversation.send", "conversation.rename", "conversation.delete"]),
        ("运行与追踪", "purple", ["run.list", "run.get", "run.cancel", "run.interrupt", "run.recover", "trace.get"]),
        ("自动化", "amber", ["automation.list", "automation.get", "automation.create", "automation.pause",
                           "automation.resume", "automation.cancel"]),
        ("审批", "rose", ["approval.list", "approval.get", "approval.approve", "approval.deny"]),
        ("交付物", "cyan", ["artifact.list", "artifact.get"]),
        ("长期记忆", "teal", ["memory.list", "memory.propose", "memory.revise", "memory.approve",
                           "memory.quarantine", "memory.history"]),
        ("Wiki", "blue", ["wiki.list", "wiki.get", "wiki.propose", "wiki.approve", "wiki.quarantine", "wiki.history"]),
        ("任务与候选", "purple", ["task.list", "task.get", "task.spec_revise", "task.plan_accept", "task.plan_reject",
                              "skill_candidate.review", "skill_candidate.quarantine"]),
        ("电脑操作", "amber", ["computer.status", "computer.request_permission", "computer.latest_observation"]),
        ("扩展管理", "cyan", ["extension.list", "extension.import.preview", "extension.import.apply",
                           "mcp.add", "mcp.set_enabled", "mcp.delete"]),
        ("Skill 与 RSI", "rose", ["skill.install", "skill.history", "skill.restore", "skill.set_enabled", "skill.delete",
                                "skill_rsi.start", "skill_rsi.history", "skill_rsi.dataset", "skill_rsi.monitor",
                                "skill_rsi.cancel", "skill_rsi.review", "skill_rsi.rollback"]),
    ]
    col_w = (1444 - 40 - 2 * 20) / 3
    col_h = 238
    for gi, (title, colour, items) in enumerate(groups):
        col = gi % 3
        row = gi // 3
        x = 48 + col * (col_w + 20)
        y = 56 + row * (col_h + 14)
        b.append(container(x - 20, y, col_w + 40, col_h, str(gi + 1), title, colour,
                           subtitle=f"{len(items)} 个方法"))
        for i, name in enumerate(items):
            yy = y + TOP + i * 14.8
            if yy > y + col_h - 14:
                break
            b.append(f'<text x="{x - 4}" y="{yy + 10}" font-size="11.4" fill="#334155">{esc(name)}</text>')

    ny = 56 + 4 * (col_h + 14) + 6
    b.append(note_line(760, ny, "70 个方法名称固定、参数与返回结构稳定：桌面端、测试、文档都按这份清单对齐；新增方法需同时更新契约测试",
                       colour="#64748B", size=12.5))
    return svg_doc(W, H, b)


def build_beginner_tests() -> str:
    W, H = 1520, 700
    b: list[str] = header(W, "测试地图 · 66 个 JUnit 用例都在测什么")

    ya = 56
    rows_a = rows(ya + TOP, 4, 42, 8)
    ha = block_h(4, 42, 8)
    b.append(container(28, ya, 760, ha, "A", "核心不变量测试（CoreRuntimeTest 27 个）", "blue",
                       subtitle="预算 / 压缩 / 审批 / 沙箱 / 记忆 / Wiki / 任务"))
    core = [
        ("预算三级", "runBudgetWarnsFinalizesAndStops：warning→finalizing→hard"),
        ("压缩闸门", "contextCompactsOldRounds… · stepContextCompactsGrowingToolHistory"),
        ("审批 HMAC", "permissionRules 三个用例：作用域优先级 + 参数绑定"),
        ("沙箱 / 检查点", "sandboxConfinesPathsAndEnvironment · checkpointCanBeClonedForRecovery"),
    ]
    for i, (t, s) in enumerate(core):
        b.append(card(48, rows_a[i], 720, 42, t, s, "blue", 13.2, 10.6))

    b.append(container(816, ya, 656, ha, "B", "RPC 与端到端（ApplicationTest 21 个）", "teal",
                       subtitle="70 个方法契约、审批流、恢复、自动化、用量"))
    rpc = [
        ("契约", "implementedMethods 包含全部 70 个 RPC_METHODS"),
        ("恢复", "runInterruptAndRecoverFlow · recoveredRunBudget…"),
        ("用量", "multiStepUsageIsAggregatedPerStep… · emptyToolOutput…"),
        ("自动化 / 技能", "automationLifecycle · skillLearningNeverAutoPromotes"),
    ]
    for i, (t, s) in enumerate(rpc):
        b.append(card(836, rows_a[i], 616, 42, t, s, "teal", 13.2, 10.6))

    yb = ya + ha + 28
    b.append(arrow_down(760, ya + ha, yb))
    rows_b = rows(yb + TOP, 4, 42, 8)
    hb = block_h(4, 42, 8)
    b.append(container(28, yb, 760, hb, "C", "Skill / RSI 与基础（SkillAnalysisTest 6 + SkillRsiTest 6）", "purple",
                       subtitle="统计检验、指纹、单点编辑、发布门槛"))
    sk = [
        ("分析统计", "bootstrap CI、符号检验、Shapley 归因、诊断"),
        ("指纹", "fingerprintMatchesCanonicalJson：规范化 JSON 哈希"),
        ("RSI 编辑", "单点锚点编辑、消融、决策门槛、留出集防泄漏"),
        ("流程", "SkillRsiTest 6 个用例覆盖 snapshot → dataset → evolve → review"),
    ]
    for i, (t, s) in enumerate(sk):
        b.append(card(48, rows_b[i], 720, 42, t, s, "purple", 13.2, 10.6))

    b.append(container(816, yb, 656, hb, "D", "Web / 数据库 / 骨架（6 个）", "amber",
                       subtitle="启动、静态资源、Origin 校验、schema 与备份"))
    web = [
        ("WebBundleTest 2", "内置前端可访问 + /rpc 拒绝非白名单 Origin"),
        ("DatabaseTest 2", "schema v6 / 21 表 / FTS5 / 升级备份"),
        ("SkeletonTest 2", "Spring Boot 上下文启动 + /health"),
        ("新增回归", "emptyToolOutputIsSentAsEmptyStringNotJsonNull"),
    ]
    for i, (t, s) in enumerate(web):
        b.append(card(836, rows_b[i], 616, 42, t, s, "amber", 13.2, 10.6))

    ny = yb + hb + 30
    b.append(note_line(760, ny, "运行：cd backend-java && mvn -B test（66 passed）；每修一个 bug 都先补一个会失败的测试，再修到通过",
                       colour="#64748B", size=12.5))
    return svg_doc(W, H, b)


def main() -> None:
    builders = {
        "architecture-overview.svg": build_overview,
        "run-loop.svg": build_run_loop,
        "context-governance.svg": build_context,
        "memory-system.svg": build_memory,
        "tool-governance.svg": build_tools,
        "skill-rsi.svg": build_skills,
        "run-state.svg": build_state,
        "plan-mode.svg": build_plan,
        "approval-flow.svg": build_approval,
        "automation-flow.svg": build_automation,
        "post-run.svg": build_post_run,
        "mcp-flow.svg": build_mcp,
        "computer-flow.svg": build_computer,
        "observability.svg": build_events,
        "task-state.svg": build_task,
        "desktop-ui.svg": build_desktop_ui,
        "rpc-protocol.svg": build_rpc,
        "model-client.svg": build_model_client,
        "tool-catalog.svg": build_tool_catalog,
        "compression-pipeline.svg": build_compression,
        "memory-storage.svg": build_memory_storage,
        "security-layers.svg": build_security,
        "rsi-engines.svg": build_rsi_engines,
        "deployment.svg": build_deployment,
        "beginner-map.svg": build_beginner_map,
        "beginner-start.svg": build_beginner_start,
        "beginner-flow.svg": build_beginner_flow,
        "beginner-tables.svg": build_beginner_tables,
        "beginner-rpc.svg": build_beginner_rpc,
        "beginner-tests.svg": build_beginner_tests,
    }
    for name, fn in builders.items():
        path = OUT / name
        path.write_text(fn(), encoding="utf-8")
        print(f"wrote {path.name} ({path.stat().st_size} bytes)")


if __name__ == "__main__":
    sys.exit(main())
