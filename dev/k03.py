"""Render a local K03 gateway replay. No arbitrary file or endpoint selection."""
import json
from html import escape
from pathlib import Path

TARGET = Path(__file__).resolve().parents[1] / "target"
REPORT = TARGET / "k03-offline.json"
TEST_REPORT = TARGET / "k03-routing.json"
SCENARIOS = {
    "PRIMARY": ("按绑定首选", "主部署获准且可用，直接完成。"),
    "REVERSED": ("交换主备", "同样的输入，交换绑定顺序后优先调用 @beta。"),
    "FALLBACK": ("首段前降级", "首选返回 503，尚无可见内容，改用同供应商的获准备选。失败调用缺少费用回执。"),
    "UNPRICED": ("缺少费率", "主部署完成，模拟费率未配置，无法估算费用。"),
    "INTERRUPTED": ("首段后中断", "已输出首段，保留片段并终止。未重试或拼接备用回答。"),
    "PRIMARY_DISABLED": ("主部署禁用", "主部署不可选，整条绑定拒绝执行，不绕到备选。"),
    "BACKUP_DISABLED": ("备选禁用", "备选不可选，整条绑定在调用前被拒绝。"),
    "DIFFERENT_PROVIDER": ("供应商不同", "两条部署各自获准，但不允许组合为跨供应商主备。"),
    "NOT_GRANTED": ("备选未授权", "备选不属于当前应用的授权范围，绑定被拒绝。"),
    "BUDGET": ("预算不足", "预算降至 1 微美元，无法覆盖主备调用上限。"),
}


def card(trace):
    title, reason = SCENARIOS[trace["scenario"]]
    attempts = trace["attempts"]
    hits = trace["hits"]
    failures = trace["failures"]
    selected = trace["selected"]
    cost = trace["estimatedMicrounits"]
    # Do not present the fixture's expected explanation when the gateway disagrees.
    expected = {
        "PRIMARY": (["@alpha"], [], "@alpha"), "REVERSED": (["@beta"], [], "@beta"),
        "FALLBACK": (["@alpha", "@beta"], ["MODEL_HTTP_503"], "@beta"),
        "UNPRICED": (["@alpha"], [], "@alpha"),
        "INTERRUPTED": (["@alpha"], ["STREAM_INTERRUPTED"], None),
        "PRIMARY_DISABLED": ([], ["MODEL_DISABLED"], None),
        "BACKUP_DISABLED": ([], ["MODEL_DISABLED"], None),
        "DIFFERENT_PROVIDER": ([], ["RESOURCE_FORBIDDEN"], None),
        "NOT_GRANTED": ([], ["RESOURCE_FORBIDDEN"], None),
        "BUDGET": ([], ["BUDGET_EXCEEDED"], None),
    }
    if ((hits, failures, selected) != expected[trace["scenario"]] or attempts != hits
            or trace["degraded"] != (trace["scenario"] == "FALLBACK")):
        reason = "观测与预设场景不符，请核对派发和模拟端命中记录。"
    amount = f"{cost} 微美元（估算）" if type(cost) is int and cost >= 0 and not failures else "未知"
    if not attempts and not hits:
        amount = "未调用"
    status = ("已降级" if trace["degraded"] else "完成") if selected else ("中断" if attempts else "拦截")
    steps = []
    for i, model in enumerate(attempts):
        outcome = failures[i] if i < len(failures) else "完成"
        steps.append(f"{model} · {outcome}")
    path = " → ".join(steps) if steps else "未发起请求 · " + failures[0]
    return f"""
    <article class="panel pad" id="{trace['scenario']}">
      <div class="line"><h2>{title}</h2><span class="badge">{status}</span></div>
      <p>{reason}</p>
      <div class="record">
        <code>绑定 {escape(trace['binding'])}　可选 {escape('、'.join(trace['eligible']))}</code>
        <strong>{escape(path)}</strong>
        <code>模拟端命中 {len(hits)} 次 · {escape(' → '.join(hits) or '无')}</code>
        <small>最终部署 {escape(selected or '无')} · 请求 {len(attempts)} 次 · 可见 {int(trace['chunks'])} 段</small>
      </div>
      <div class="line"><strong>{amount}</strong><span>{trace['elapsedMicros']/1000:.3f} ms</span></div>
    </article>"""


def render_report():
    path = REPORT if REPORT.exists() else TEST_REPORT
    data = json.loads(path.read_text(encoding="utf-8"))
    source = "本机命令" if path == REPORT else "JUnit 测试"
    traces = data["traces"]
    ids = [row["scenario"] for row in traces]
    if (data["version"] != "k03-v2" or data["source"] != ("offline" if path == REPORT else "junit")
            or not ids or len(set(ids)) != len(ids) or not set(ids) <= SCENARIOS.keys()):
        raise ValueError("Incompatible replay")
    return f"""<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>模型路由与降级 · AI 能力平台</title>
<link rel="stylesheet" href="/app.css"><link rel="stylesheet" href="/admin.css"></head>
<body><header><div class="wrap line"><a class="manage" href="/admin">← 返回管理</a>
<span class="badge">K03 v2 · {source}</span></div></header>
<main class="wrap"><div class="title"><h1>模型路由与降级</h1>
<small>offline / k03　·　合成数据　·　{escape(data['generatedAt'])}</small></div>
<div id="notice">按绑定顺序选择，竖线左侧为首选。仅限本机、同供应商、已授权且启用的部署。
同一输入最多生成 64 个词元，主部署不重试，首段前遇到可重试错误才可降级一次。</div>
<div class="title"><p>两条模拟 Ollama 部署均按输入 8、输出 2 个词元比较。每词元输入 / 输出模拟费率为
@alpha 1 / 2、@beta 2 / 3 微美元。缺费率场景撤掉 @alpha 单价。整条路径费用缺项时显示未知。</p>
<small>时延从网关进入到返回，含校验、冷启动与退避。单次回环实测仅供复演，不参与排序。</small></div>
<div class="panels">{''.join(card(trace) for trace in traces)}</div></main></body></html>""".encode()
