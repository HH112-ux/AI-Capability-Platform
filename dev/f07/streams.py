"""Read-only rendering of this instance's verified terminal responses and event metadata."""
from html import escape
import json
from replay import Client, PROFILE, BANNER, CASES, CONTROL, verify, interleave


def exercise(mock,port,save):
    client=Client(port)
    results=[]
    for label,name,mode,case,error in [
        ("B · 课程画像", PROFILE, "normal", CASES["PROFILE-grounded"], None),
        ("B2 · 三条候选", BANNER, "resume", CONTROL, None),
        ("B2 · 长度不符", BANNER, "invalid", CASES["BANNER-m4-wrong-length"], "OUTPUT_INVALID")]:
        if mode!="invalid":
            binding=client.setup(name,"local-deterministic" if name==PROFILE else "@banner")
        mock.mode=mode
        receipt=client.submit(name,case["input"])
        path="/runs/"+receipt["runId"]
        if name==BANNER:
            prefix=client.events(path,stop=True)
            cursor=prefix[-1][0]
            tail=client.events(path,cursor)
            events=prefix+tail
            assert events==client.events(path)
        else:
            cursor=None
            events=client.events(path)
        run,row=verify(client,path,events,name,binding,error)
        if name==PROFILE:
            assert case["input"]["title"] in run["output"]["summary"]
        if mode=="resume":
            row["interleavedConsumerOnly"]=interleave(events[-2][2])
        if error:
            items=case["fixedResponse"]["candidates"]
            assert all(len(i["text"])==10 and i["length"]==11 for i in items)
        row.update(label=label,cursor=cursor,output=run["output"],validation=run["validation"],
                   timeline=[dict(seq=seq,event=kind,index=data.get("candidateIndex"),
                                  chars=len(data.get("textDelta",""))) for seq,kind,data in events])
        results.append(row)
    assert mock.calls==["resume","invalid"]
    save("streams.json",results)
    page="""<!doctype html><html lang="zh-CN"><meta charset="utf-8"><title>本库事件回放</title>
    <link rel="stylesheet" href="/app.css"><link rel="stylesheet" href="/admin.css">
    <header><div class="wrap line"><strong>AI 能力平台　/　F07 验收</strong>隔离开发桩 · 本库只读回放</div></header>
    <main class="wrap"><h1>终态快照与结构化事件</h1>
    <p>product-a　·　B 使用离线桩，B2 使用本机固定流。仅展示校验成功的输出。序号来自 SSE，快照已与任务详情核对。</p>"""
    for r in results:
        lines=[]
        for event in r["timeline"]:
            suffix=f'候选 {event["index"]}　新增 {event["chars"]} 字符' if event["index"] else ""
            lines.append(f'{event["seq"] or "–"}　{event["event"]}　{suffix}')
        content=escape(json.dumps(r["output"],ensure_ascii=False,indent=2))
        if r["error"]:
            content="OUTPUT_INVALID　·　3 × LENGTH_MISMATCH　·　实长 10 / 自报 11　·　output = null"
        page+=f"""<section class="panel"><h2>{r['label']}　{r['status']}</h2>
        <code>{r['capability']} v1　·　{r['runId']}　·　绑定编号 {r['revision']}</code>
        <p>契约 <code>{r['contractHash']}</code></p>
        <pre>{content}</pre><details><summary>事件 {r['events']} 条　·　增量 {r['deltas']} 条　·　{'自 #'+str(r['cursor'])+' 续读，与全读一致' if r['cursor'] else '全读'}　·　查看回放</summary>
        <pre>{escape(chr(10).join(lines))}</pre></details></section>"""
    return page+"</main></html>"
