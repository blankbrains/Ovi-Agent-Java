"""Build the Ovi-Agent documentation site under docs/.

Layout (served by GitHub Pages from /docs on main):

    docs/index.html          landing page (single edition)
    docs/java/index.html     project guide, rendered from docs/java/PROJECT_GUIDE.md
    docs/diagrams/*.svg      diagram assets (referenced as ../diagrams/...)

Everything is self-contained: inline CSS/JS, no external requests.
Run with no arguments to rebuild every page:

    python scripts/build_docs_site.py
"""
from __future__ import annotations

import re
import sys
from pathlib import Path

import markdown

ROOT = Path(__file__).resolve().parent.parent
DOCS = ROOT / "docs"

REPO = "https://github.com/blankbrains/Ovi-Agent-Java"
SITE = "https://blankbrains.github.io/Ovi-Agent-Java/"

GUIDE = {
    "key": "java",
    "label": "Java 版",
    "source": DOCS / "java" / "PROJECT_GUIDE.md",
    "desc": "面向新手的超详细项目指南：Spring Boot 3.5 + Java 17 + sqlite-jdbc 后端；Electron 桌面端；JSON-RPC 2.0 70 个方法；SQLite schema v6；审批/沙箱/记忆/Skill RSI；30 张架构图。",
}


def slug(text: str, separator: str = "-") -> str:
    """GitHub-style heading anchor, matching the in-document TOC links."""
    value = text.strip().lower()
    value = re.sub(r"[^\w\u4e00-\u9fff\- ]", "", value)
    return value.replace(" ", separator)


def strip_inline_toc(source: str) -> str:
    """The site has a sticky sidebar TOC, so drop the in-document '## 目录' block."""
    text = source
    start = text.find("## 目录")
    if start == -1:
        return text
    end = text.find("\n---", start)
    if end == -1:
        return text
    return text[:start] + text[end:]


# --------------------------------------------------------------------------- #
# CSS
# --------------------------------------------------------------------------- #
CSS = """
:root{
  --bg:#ffffff; --bg-soft:#f7f9fc; --ink:#0f172a; --muted:#5b6b82; --line:#e6ecf5;
  --blue:#2563eb; --blue-soft:#eaf2fe; --code-bg:#f1f5f9; --radius:14px;
}
*{box-sizing:border-box}
html{scroll-behavior:smooth;scroll-padding-top:78px}
body{
  margin:0;background:var(--bg);color:var(--ink);
  font-family:-apple-system,BlinkMacSystemFont,"Segoe UI","Microsoft YaHei","PingFang SC","Noto Sans CJK SC",sans-serif;
  font-size:15.5px;line-height:1.78;-webkit-font-smoothing:antialiased;
}
a{color:var(--blue);text-decoration:none}
a:hover{text-decoration:underline}
/* top bar */
.topbar{
  position:sticky;top:0;z-index:50;display:flex;align-items:center;gap:14px;
  padding:12px 26px;background:rgba(255,255,255,.92);backdrop-filter:blur(10px);
  border-bottom:1px solid var(--line);
}
.topbar .brand{display:flex;align-items:center;gap:10px;font-weight:800;font-size:17px;letter-spacing:.2px;color:var(--ink)}
.topbar .brand:hover{text-decoration:none}
.topbar .dot{width:22px;height:22px;border-radius:8px;background:linear-gradient(135deg,#2563eb,#7c3aed);box-shadow:0 4px 10px rgba(37,99,235,.28)}
.topbar .tag{font-size:12px;color:var(--muted);font-weight:500;margin-left:2px}
.topbar .spacer{flex:1}
.topbar .nav{display:flex;align-items:center;gap:8px}
.topbar .nav a{
  font-size:12.5px;font-weight:600;color:#334155;border:1px solid var(--line);border-radius:999px;
  padding:5px 13px;background:#fff;
}
.topbar .nav a:hover{text-decoration:none;background:var(--bg-soft)}
.topbar .nav a.active{background:linear-gradient(135deg,#2563eb,#4f46e5);color:#fff;border-color:transparent;box-shadow:0 3px 8px rgba(37,99,235,.25)}
/* layout */
.layout{display:grid;grid-template-columns:272px minmax(0,1fr);gap:0;align-items:start}
.sidebar{
  position:sticky;top:69px;height:calc(100vh - 69px);overflow-y:auto;
  background:var(--bg-soft);border-right:1px solid var(--line);padding:18px 14px 40px 20px;
}
.sidebar h4{margin:4px 0 10px;font-size:12px;letter-spacing:.08em;color:var(--muted);text-transform:uppercase}
.sidebar ul{margin:0;padding:0;list-style:none}
.sidebar > div > ul > li > a{display:block;padding:5px 8px;border-radius:8px;font-size:13.5px;color:#1f2937;font-weight:600;margin:2px 0}
.sidebar ul ul{margin:0 0 6px 10px;padding-left:8px;border-left:1px solid var(--line)}
.sidebar ul ul a{display:block;padding:3px 8px;border-radius:8px;font-size:12.5px;color:#5b6b82;font-weight:400;line-height:1.5}
.sidebar a:hover{background:#e9f1fe;text-decoration:none}
.sidebar a.active{background:#e3eefe;color:#1d4ed8}
.content{max-width:1120px;padding:34px 46px 100px;margin:0 auto;min-width:0}
/* typography */
.content h1{font-size:30px;line-height:1.3;margin:6px 0 6px;letter-spacing:-.4px}
.content blockquote{
  margin:16px 0 26px;padding:12px 16px;background:var(--bg-soft);
  border:1px solid var(--line);border-left:4px solid var(--blue);border-radius:12px;color:#475569;font-size:14px;
}
.content blockquote p{margin:4px 0}
.content h2{
  font-size:23px;margin:46px 0 14px;padding-bottom:10px;border-bottom:1px solid var(--line);
  letter-spacing:-.2px;
}
.content h3{font-size:17.5px;margin:30px 0 10px;color:#1e293b}
.content h4{font-size:15px;margin:22px 0 8px;color:#334155}
.content p{margin:10px 0}
.content ul,.content ol{padding-left:24px;margin:10px 0}
.content li{margin:5px 0}
.content li>p{margin:4px 0}
.content hr{border:0;border-top:1px solid var(--line);margin:38px 0}
/* inline code + code blocks */
code{
  font-family:ui-monospace,SFMono-Regular,Menlo,Consolas,"Liberation Mono",monospace;
  font-size:.88em;background:var(--code-bg);color:#0f172a;padding:1.5px 6px;border-radius:6px;
  border:1px solid #e2e8f0;
}
pre{
  background:#0f172a;color:#e2e8f0;padding:16px 18px;border-radius:12px;overflow-x:auto;
  border:1px solid #1e293b;margin:14px 0;
}
pre code{background:transparent;border:0;color:inherit;padding:0;font-size:12.8px;line-height:1.65}
/* tables */
table{
  width:100%;border-collapse:separate;border-spacing:0;margin:16px 0;font-size:13.5px;
  border:1px solid var(--line);border-radius:12px;overflow:hidden;
}
thead th{background:var(--bg-soft);text-align:left;font-weight:700;color:#0f172a}
th,td{padding:9px 12px;border-bottom:1px solid var(--line);vertical-align:top;line-height:1.62}
tbody tr:nth-child(even) td{background:#fbfcfe}
tbody tr:last-child td{border-bottom:0}
/* images + captions */
.content img{
  display:block;max-width:100%;height:auto;margin:18px auto 6px;
  border:1px solid var(--line);border-radius:14px;background:#fff;
  box-shadow:0 6px 22px rgba(15,23,42,.08);
}
.content p.caption{text-align:center;font-size:12.5px;color:var(--muted);margin:0 0 20px}
/* misc */
.totop{
  position:fixed;right:22px;bottom:22px;z-index:60;width:40px;height:40px;border-radius:12px;
  border:1px solid var(--line);background:#fff;color:#334155;cursor:pointer;font-size:16px;
  box-shadow:0 6px 18px rgba(15,23,42,.12);display:none;
}
.totop.show{display:block}
.totop:hover{background:var(--bg-soft)}
/* landing page */
.landing{max-width:980px;margin:0 auto;padding:64px 28px 90px}
.landing .hero{text-align:center;margin-bottom:46px}
.landing .hero .logo{
  width:64px;height:64px;border-radius:20px;margin:0 auto 20px;
  background:linear-gradient(135deg,#2563eb,#7c3aed);box-shadow:0 14px 30px rgba(37,99,235,.28);
}
.landing h1{font-size:38px;line-height:1.2;margin:0 0 12px;letter-spacing:-.8px}
.landing .sub{font-size:16px;color:var(--muted);max-width:680px;margin:0 auto;line-height:1.7}
.landing .chips{display:flex;gap:10px;justify-content:center;flex-wrap:wrap;margin-top:22px}
.landing .chip{
  font-size:12.5px;font-weight:600;padding:5px 13px;border-radius:999px;
  border:1px solid var(--line);background:var(--bg-soft);color:#475569;
}
.landing .cta{display:flex;gap:12px;justify-content:center;flex-wrap:wrap;margin-top:26px}
.landing .cta a{
  font-size:14px;font-weight:700;padding:10px 22px;border-radius:999px;border:1px solid var(--line);background:#fff;color:#1f2937;
}
.landing .cta a.primary{background:linear-gradient(135deg,#2563eb,#4f46e5);color:#fff;border-color:transparent;box-shadow:0 10px 24px rgba(37,99,235,.28)}
.landing .cards{display:grid;grid-template-columns:repeat(3,1fr);gap:18px;margin-top:46px}
.fcard{
  display:block;border:1px solid var(--line);border-radius:18px;padding:22px 22px 18px;
  background:#fff;box-shadow:0 8px 26px rgba(15,23,42,.06);color:var(--ink);
  transition:transform .16s ease, box-shadow .16s ease, border-color .16s ease;
}
.fcard:hover{text-decoration:none;transform:translateY(-3px);box-shadow:0 16px 38px rgba(15,23,42,.12);border-color:#c7d7f5}
.fcard .ic{font-size:13px;font-weight:800;color:var(--blue);letter-spacing:.04em}
.fcard .name{font-size:16.5px;font-weight:800;margin:6px 0 6px;letter-spacing:-.2px}
.fcard .desc{font-size:13.5px;color:#5b6b82;line-height:1.7;margin:0}
.landing .foot{margin-top:44px;text-align:center;color:#94a3b8;font-size:12.5px;line-height:1.9}
.landing .foot code{font-size:.92em}
@media (max-width:1000px){
  .layout{grid-template-columns:1fr}
  .sidebar{position:static;height:auto;border-right:0;border-bottom:1px solid var(--line)}
  .content{padding:24px 18px 72px}
  .landing .cards{grid-template-columns:1fr}
  .landing h1{font-size:30px}
}
@media print{
  .topbar,.sidebar,.totop{display:none}
  .layout{display:block}
  .content{max-width:none;padding:0}
  pre{white-space:pre-wrap}
}
"""

JS = """
(function(){
  var bars = document.querySelectorAll('.sidebar a[href^="#"]');
  var map = new Map();
  bars.forEach(function(a){ map.set(decodeURIComponent(a.getAttribute('href')).slice(1), a); });
  var heads = Array.prototype.slice.call(document.querySelectorAll('.content h2[id], .content h3[id]'));
  function mark(id){
    bars.forEach(function(a){ a.classList.remove('active'); });
    var hit = null;
    for (var i = 0; i < heads.length; i++) {
      if (heads[i].id === id) { hit = heads[i]; break; }
    }
    if (!hit) return;
    var link = map.get(hit.id);
    if (link) {
      link.classList.add('active');
      var top = document.querySelector('.sidebar');
      var y = link.offsetTop - top.offsetTop - 90;
      if (y > 0) top.scrollTo({ top: y, behavior: 'smooth' });
    }
  }
  var io = new IntersectionObserver(function(entries){
    entries.forEach(function(e){ if (e.isIntersecting) mark(e.target.id); });
  }, { rootMargin: '-70px 0px -76% 0px', threshold: 0 });
  heads.forEach(function(h){ io.observe(h); });
  var btn = document.querySelector('.totop');
  if (btn) {
    window.addEventListener('scroll', function(){
      btn.classList.toggle('show', window.scrollY > 600);
    });
    btn.addEventListener('click', function(){ window.scrollTo({ top: 0, behavior: 'smooth' }); });
  }
})();
"""


# --------------------------------------------------------------------------- #
# shared pieces
# --------------------------------------------------------------------------- #
def topbar(subtitle: str, active: str, prefix: str) -> str:
    doc_cls = "active" if active == GUIDE["key"] else ""
    return (
        '<header class="topbar">\n'
        f'  <a class="brand" href="{prefix}" title="Ovi-Agent 文档"><span class="dot"></span>Ovi-Agent'
        f'<span class="tag">{subtitle}</span></a>\n'
        '  <div class="spacer"></div>\n'
        f'  <nav class="nav">'
        f'<a class="{doc_cls}" href="{prefix}java/">项目文档</a>'
        f'<a href="{prefix}#architecture">架构图</a>'
        f'<a target="_blank" rel="noopener" href="{REPO}">GitHub</a>'
        f'</nav>\n'
        '</header>\n'
    )


# --------------------------------------------------------------------------- #
# pages
# --------------------------------------------------------------------------- #
def render_doc(guide: dict) -> str:
    source = guide["source"].read_text(encoding="utf-8")
    source = strip_inline_toc(source)
    md = markdown.Markdown(
        extensions=["extra", "toc", "sane_lists"],
        extension_configs={
            "toc": {"slugify": slug, "toc_depth": "2-3", "permalink": False},
        },
    )
    body = md.convert(source)
    toc_html = md.toc

    # caption paragraphs -> styled captions
    body = re.sub(
        r"<p>\s*<em>(图[：:].*?)</em>\s*</p>",
        lambda m: f'<p class="caption">{m.group(1)}</p>',
        body,
    )
    # diagrams live one level up: diagrams/x.svg -> ../diagrams/x.svg
    body = body.replace('src="diagrams/', 'src="../diagrams/')
    body = body.replace('href="diagrams/', 'href="../diagrams/')
    # external links open in a new tab
    body = body.replace('href="https://github.com/', 'target="_blank" rel="noopener" href="https://github.com/')

    title = 'Ovi-Agent 项目文档 · Java 版'
    return f"""<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>{title}</title>
<meta name="description" content="Ovi-Agent：从零实现的长任务本地 AI Agent Harness（Java 17 + Spring Boot 3）。">
<style>{CSS}</style>
</head>
<body>
{topbar("Java 版", guide["key"], "../")}
<div class="layout">
  <aside class="sidebar" aria-label="文档目录">
    <h4>目录</h4>
    {toc_html}
  </aside>
  <main class="content">
{body}
  </main>
</div>
<button class="totop" aria-label="回到顶部" title="回到顶部">↑</button>
<script>{JS}</script>
</body>
</html>
"""


FEATURES = [
    ("01", "长任务运行时", "Run 状态机、检查点、中断/恢复、三级预算（token + 模型调用）、重复调用与停滞守卫、证据与完整 Trace。"),
    ("02", "上下文治理", "每步预算推导、长工具结果首尾截断、旧前缀滚动摘要（模型总结 + 校验 + 回退）、按轮次丢弃与上限校验。"),
    ("03", "工具治理与安全", "Plan 白名单、tool_catalog 按需激活、审批作用域 once/run/conversation/global、HMAC 参数绑定、Seatbelt 沙箱、SSRF 校验。"),
    ("04", "分层记忆与知识", "长期记忆、核心记忆、Wiki、Task Spec 全部候选制 + 5 项人工检查；SQLite + Markdown 双存储，FTS5 trigram + 向量 RRF。"),
    ("05", "扩展与自进化", "MCP 子进程管理、Skill 安装/版本/恢复、重复成功轨迹 → Skill 候选 → 受控 A/B 评测（RSI）→ 人工复核 → 发布/回滚。"),
    ("06", "自动化与交付", "once/interval/cron 调度（IANA 时区）、BEGIN IMMEDIATE 幂等认领、文件与 URL 交付物发布、下载鉴权。"),
]


def render_landing() -> str:
    cards = "".join(
        f'<a class="fcard" href="java/#{anchor}">'
        f'<div class="ic">{num}</div><div class="name">{name}</div><p class="desc">{desc}</p></a>'
        for (num, name, desc, anchor) in [
            (FEATURES[0][0], FEATURES[0][1], FEATURES[0][2], "七agent-runtime-与-agent-loop"),
            (FEATURES[1][0], FEATURES[1][1], FEATURES[1][2], "九上下文治理与分层记忆"),
            (FEATURES[2][0], FEATURES[2][1], FEATURES[2][2], "十三工具治理审批与沙箱"),
            (FEATURES[3][0], FEATURES[3][1], FEATURES[3][2], "十长期记忆和任务状态"),
            (FEATURES[4][0], FEATURES[4][1], FEATURES[4][2], "十四mcp-与-skill-扩展自进化"),
            (FEATURES[5][0], FEATURES[5][1], FEATURES[5][2], "十五自动化证据与交付物"),
        ]
    )
    return f"""<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Ovi-Agent 项目文档</title>
<meta name="description" content="Ovi-Agent：从零实现的长任务本地 AI Agent Harness —— Electron 桌面工作台 + Java 17 / Spring Boot 3 Host。">
<style>{CSS}</style>
</head>
<body>
{topbar("项目文档", "", "")}
<div class="landing">
  <div class="hero">
    <div class="logo"></div>
    <h1>Ovi-Agent</h1>
    <p class="sub">从零实现的长任务本地 AI Agent Harness —— Electron 桌面工作台 + Java Host（Spring Boot 3 + Java 17），覆盖 Run 生命周期、检查点恢复、上下文治理、审批沙箱、分层记忆、MCP 与 Skill 自进化。</p>
    <div class="chips">
      <span class="chip">Java 17 + Spring Boot 3.5</span>
      <span class="chip">JSON-RPC 2.0 · 70 方法</span>
      <span class="chip">SQLite schema v6 · FTS5</span>
      <span class="chip">66 JUnit 用例</span>
      <span class="chip">三阶段 Docker 镜像</span>
    </div>
    <div class="cta">
      <a class="primary" href="java/">阅读项目文档 →</a>
      <a target="_blank" rel="noopener" href="{REPO}">GitHub 仓库 ↗</a>
      <a href="#architecture">架构图</a>
    </div>
  </div>
  <div class="cards">{cards}</div>
  <div class="foot" id="architecture">
    <h3 style="color:#1f2937;font-size:17px;font-weight:800;margin:0 0 16px">架构图</h3>
    <p style="margin:0 0 10px">30 张彩色分层架构图（含 6 张新手导览图），覆盖整体架构、Run 主循环、上下文压缩、审批、安全、记忆、RSI 与部署：<a href="java/#附录架构图索引">见文档附录</a>。</p>
    <p>仓库：<a target="_blank" rel="noopener" href="{REPO}">blankbrains/Ovi-Agent-Java</a> ｜ 站点：<code>{SITE}</code></p>
  </div>
</div>
</body>
</html>
"""


def write_page(path: Path, html: str) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(html, encoding="utf-8", newline="\n")
    print(f"wrote {path.relative_to(ROOT)} ({path.stat().st_size} bytes)")


def main() -> int:
    write_page(DOCS / "index.html", render_landing())
    write_page(DOCS / GUIDE["key"] / "index.html", render_doc(GUIDE))
    return 0


if __name__ == "__main__":
    sys.exit(main())
