"""Build the Ovi-Agent Java edition documentation site under docs/.

Layout (served by GitHub Pages from /docs on main):

    docs/index.html          landing page with a version switcher
    docs/java/index.html     Java edition, rendered from docs/java/PROJECT_GUIDE.md
    docs/python/index.html   redirect card -> Python edition (separate repository)
    docs/diagrams/*.svg      diagram assets (referenced as ../diagrams/...)

This repository is the independent Java edition: its own docs, its own GitHub
Pages site, its own backend. The Python edition lives in a separate repository
(https://github.com/blankbrains/Ovi-Agent) with its own site at
https://blankbrains.github.io/Ovi-Agent/ . The version switcher links the two
sites together.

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

JAVA_REPO = "https://github.com/blankbrains/Ovi-Agent-Java"
PYTHON_REPO = "https://github.com/blankbrains/Ovi-Agent"
PYTHON_SITE = "https://blankbrains.github.io/Ovi-Agent/"

VERSIONS = [
    {
        "key": "java",
        "label": "Java 版",
        "short": "Java",
        "source": DOCS / "java" / "PROJECT_GUIDE.md",
        "status": "当前版本",
        "badge": "stable",
        "desc": "Spring Boot 3.5 + Java 17 + sqlite-jdbc 后端，与 Python 版对外契约 1:1 兼容（70 个 RPC 方法 / SQLite schema v6 / 行为不变量）。",
        "external": False,
        "repo": JAVA_REPO,
    },
    {
        "key": "python",
        "label": "Python 版",
        "short": "Python",
        "source": None,
        "status": "独立仓库",
        "badge": "stable",
        "desc": "FastAPI + uvicorn + aiosqlite 后端，独立仓库与独立文档站。",
        "external": True,
        "repo": PYTHON_REPO,
        "site": PYTHON_SITE,
    },
]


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
.topbar .gh{
  font-size:12.5px;color:#334155;border:1px solid var(--line);border-radius:999px;
  padding:5px 12px;background:#fff;
}
.topbar .gh:hover{text-decoration:none;background:var(--bg-soft)}
/* version switcher */
.versions{display:flex;align-items:center;gap:4px;padding:3px;border:1px solid var(--line);border-radius:999px;background:#fff}
.versions a{
  font-size:12.5px;font-weight:600;color:#5b6b82;padding:4px 13px;border-radius:999px;line-height:1.5;
}
.versions a:hover{text-decoration:none;color:#1d4ed8;background:#eff6ff}
.versions a.active{background:linear-gradient(135deg,#2563eb,#4f46e5);color:#fff;box-shadow:0 3px 8px rgba(37,99,235,.25)}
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
.landing .sub{font-size:16px;color:var(--muted);max-width:640px;margin:0 auto;line-height:1.7}
.landing .chips{display:flex;gap:10px;justify-content:center;flex-wrap:wrap;margin-top:22px}
.landing .chip{
  font-size:12.5px;font-weight:600;padding:5px 13px;border-radius:999px;
  border:1px solid var(--line);background:var(--bg-soft);color:#475569;
}
.landing .cards{display:grid;grid-template-columns:1fr 1fr;gap:22px}
.vcard{
  display:block;border:1px solid var(--line);border-radius:20px;padding:26px 26px 22px;
  background:#fff;box-shadow:0 8px 26px rgba(15,23,42,.07);color:var(--ink);
  transition:transform .16s ease, box-shadow .16s ease, border-color .16s ease;
}
.vcard:hover{text-decoration:none;transform:translateY(-3px);box-shadow:0 16px 38px rgba(15,23,42,.12);border-color:#c7d7f5}
.vcard .head{display:flex;align-items:center;gap:10px;margin-bottom:8px}
.vcard .name{font-size:20px;font-weight:800;letter-spacing:-.2px}
.vcard .badge{font-size:11.5px;font-weight:700;padding:3px 10px;border-radius:999px;margin-left:auto}
.badge.stable{background:#e6f7ef;color:#0b7a52;border:1px solid #b7e5cf}
.badge.wip{background:#fff4e0;color:#b45309;border:1px solid #f6d6a6}
.vcard .desc{font-size:14px;color:#5b6b82;line-height:1.7;margin:0 0 14px;min-height:48px}
.vcard .go{font-size:13px;font-weight:700;color:var(--blue)}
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
  .topbar,.sidebar,.totop,.versions{display:none}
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
def version_switcher(active: str, prefix: str) -> str:
    """Version pills; external editions point at their own site."""
    links = []
    for item in VERSIONS:
        cls = "active" if item["key"] == active else ""
        if item.get("external"):
            href = item["site"]
            links.append(f'<a class="{cls}" href="{href}" target="_blank" rel="noopener">{item["short"]} ↗</a>')
        else:
            links.append(f'<a class="{cls}" href="{prefix}{item["key"]}/">{item["short"]}</a>')
    return '<div class="versions">' + "".join(links) + "</div>"


def topbar(subtitle: str, active: str, prefix: str) -> str:
    repo = JAVA_REPO
    return (
        '<header class="topbar">\n'
        f'  <a class="brand" href="{prefix}" title="返回版本选择"><span class="dot"></span>Ovi-Agent'
        f'<span class="tag">{subtitle}</span></a>\n'
        '  <div class="spacer"></div>\n'
        f'  {version_switcher(active, prefix)}\n'
        f'  <a class="gh" target="_blank" rel="noopener" href="{repo}">GitHub 仓库</a>\n'
        '</header>\n'
    )


# --------------------------------------------------------------------------- #
# pages
# --------------------------------------------------------------------------- #
def render_doc(version: dict) -> str:
    source = version["source"].read_text(encoding="utf-8")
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

    title = f'Ovi-Agent 项目文档 · {version["label"]}'
    return f"""<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>{title}</title>
<meta name="description" content="Ovi-Agent：从零实现的长任务本地 AI Agent Harness（{version["label"]}）。">
<style>{CSS}</style>
</head>
<body>
{topbar(version["label"], version["key"], "../")}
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


def render_landing() -> str:
    cards = []
    for item in VERSIONS:
        if item.get("external"):
            href = item["site"]
            badge = f'<span class="badge {item["badge"]}">{item["status"]}</span>'
            go = "前往 Python 版文档站 ↗"
            target = ' target="_blank" rel="noopener"'
        else:
            href = f'{item["key"]}/'
            badge = f'<span class="badge {item["badge"]}">{item["status"]}</span>'
            go = "查看文档 →"
            target = ""
        cards.append(
            f'<a class="vcard" href="{href}"{target}>'
            f'<div class="head"><span class="name">{item["label"]}</span>{badge}</div>'
            f'<p class="desc">{item["desc"]}</p>'
            f'<div class="go">{go}</div>'
            f'</a>'
        )
    return f"""<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Ovi-Agent 项目文档（Java 版）</title>
<meta name="description" content="Ovi-Agent Java 版文档站；Python 版为独立仓库与独立站点。">
<style>{CSS}</style>
</head>
<body>
{topbar("项目文档 · Java 版", "", "")}
<div class="landing">
  <div class="hero">
    <div class="logo"></div>
    <h1>Ovi-Agent 项目文档</h1>
    <p class="sub">从零实现的长任务本地 AI Agent Harness —— Electron 桌面工作台 + 本地 Host，覆盖 Run 生命周期、检查点恢复、上下文治理、审批沙箱、记忆与 Skill 自进化。本仓库是 <b>Java 后端移植版</b>，与 Python 版两套独立并存。</p>
    <div class="chips">
      <span class="chip">Java 17 + Spring Boot 3.5</span>
      <span class="chip">JSON-RPC 2.0 · 70 方法</span>
      <span class="chip">SQLite schema v6</span>
      <span class="chip">契约 1:1 兼容</span>
      <span class="chip">62 JUnit 全绿</span>
    </div>
  </div>
  <div class="cards">
    {"".join(cards)}
  </div>
  <div class="foot">
    本仓库：<a target="_blank" rel="noopener" href="{JAVA_REPO}">blankbrains/Ovi-Agent-Java</a> ｜
    Python 版：<a target="_blank" rel="noopener" href="{PYTHON_REPO}">blankbrains/Ovi-Agent</a>（<a target="_blank" rel="noopener" href="{PYTHON_SITE}">独立文档站</a>）<br>
    图表资源 <code>/diagrams/</code> 两版共用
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
    # landing page with version switcher
    write_page(DOCS / "index.html", render_landing())
    # Java edition (the only in-repo document)
    java = next(v for v in VERSIONS if v["key"] == "java")
    write_page(DOCS / "java" / "index.html", render_doc(java))
    return 0


if __name__ == "__main__":
    sys.exit(main())
