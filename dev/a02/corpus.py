"""Versioned synthetic inputs and fixed model responses for the M4 v1 executor."""

from copy import deepcopy


REVISION = "a02-synthetic-v1"
MODEL = "fixed-response-v1"
PROMPT_REVISION = "a02-control-v1"
CONTROL = "仅依据输入字段，按发布的输出结构返回中文 JSON。"
SCENES = {
    "COURSE_DETAIL": (200, 500, 300, {
        "courseName": "纸上观鸟", "categoryName": "自然观察", "levelName": "入门",
        "description": "用纸笔记录鸟的轮廓、动作与观察顺序，区分看到的细节和自己的推测。",
        "chapterTitles": ["轮廓速写", "动作记录", "回读笔记"],
        "lessonTitles": ["画出轮廓", "排序动作", "标注不确定的细节"],
    }),
    "NOTICE": (100, 300, 180, {
        "noticeType": "更新", "title": "纸上观鸟练习单更新",
        "keyPoints": ["练习单新增动作记录栏", "旧笔记可继续使用", "按观察顺序填写动作"],
    }),
    "BANNER": (10, 30, 20, {
        "activityName": "纸上观鸟", "sellingPoints": ["轮廓速写", "动作记录"], "ctaText": "看看练习",
    }),
    "COUPON": (15, 50, 30, {
        "couponName": "观鸟练习券", "couponType": "折扣", "discountText": "八折",
        "validityText": "本周内", "scopeText": "纸上观鸟课程",
    }),
}

# Three editorial drafts per scene. Mechanical edge cases below are deliberately separate.
COPY = {
    "COURSE_DETAIL": [
        "看到一只鸟时，你先记下什么？《纸上观鸟》从这个问题开始。先在纸上勾出身体的大致轮廓，再把观察到的动作按发生顺序写下来。看不清的部位可以留下记号，回读时把它和自己确实看到的细节分开。轮廓速写、动作记录和回读笔记是这门入门课的三个章节。你可以对照线条和文字，看看哪些描述来自眼前的动作，哪些只是根据轮廓作出的猜测。课程的练习围绕纸笔记录展开，重点是把一次观察说清楚，让笔记留下当时能辨认的细节和仍有疑问的地方。",
        "翻开一页观察笔记，怎样知道哪一句写的是眼前所见，哪一句是事后推测？《纸上观鸟》把回读笔记放在轮廓速写和动作记录之后。先用线条抓住鸟的外形，再把它的动作依次写下，最后回看图文是否能对应起来。入门练习依次涉及画出轮廓、排序动作和标注不确定的细节。读到一处没有看清的动作时，可以在那句话旁留下疑问，把判断留在观察记录之外。这样的回读给最初的速写留下解释空间，也让下一次查看笔记的人知道哪些细节当时看得清楚。",
        "把轮廓画在纸上，再把动作写在旁边，是《纸上观鸟》的练习起点。这门自然观察入门课围绕三种工作展开。画轮廓时关注看得见的外形，记录动作时注意先后次序，回读时检查文字里有没有混入推测。你可以沿着纸上的线条读一遍动作记录，指认哪一处来自亲眼所见，哪一处需要加上不确定的标记。各课时从画出轮廓走到排序动作，再回到细节标注，适合想用纸笔整理观察的人。最后留下的是一页能追溯观察次序的记录，其中的疑点也有清楚的位置。",
    ],
    "NOTICE": [
        "纸上观鸟练习单更新了。这次新增了动作记录栏，可把观察到的动作依次写在对应位置。已经写过的旧笔记可以继续使用。填写新栏时，请从最先看到的动作写起，再写接下来发生的动作，保留观察时的先后关系，回看时便能按原来的顺序阅读。",
        "已经在用旧笔记的同学，可以继续用它记录纸上观鸟练习。更新后的练习单新增一栏，专门留给观察到的动作。使用这张练习单时，先记最早看到的动作，再记后面的动作。请按实际观察顺序填写，这样回读这一栏时能看出各个动作的先后。",
        "填写动作时，请依次记录自己先看到什么、随后又看到什么。纸上观鸟练习单这次增加了动作记录栏，方便在同一处回看先后顺序。如果手边已经有旧笔记，仍可继续使用。使用新增栏目的同学，请把动作按当时观察的次序写下即可。",
    ],
    "BANNER": ["纸上观鸟，从轮廓速写开始。", "鸟儿刚才做了什么？动笔记下它的动作。", "沿着笔下的轮廓，看看观鸟练习。"],
    "COUPON": ["本周内，纸上观鸟课程可用观鸟练习券享八折。", "准备做纸上观鸟练习？本周内用券可享八折。", "八折观鸟练习券适用于纸上观鸟课程，有效期为本周内。"],
}


def case(group, suffix, request, response=None, errors=(), note="", pair=None):
    status = "INVALID_INPUT" if response is None else "OUTPUT_INVALID" if errors else "COMPLETE"
    return dict(caseId=f"{group}-{suffix}", group=group, input=deepcopy(request),
                fixedResponse=deepcopy(response), expected=status, diagnostics=list(errors),
                observation=note, twoUsableDistinct=pair)


def candidates(texts, declared=None):
    if declared is None:
        declared = [len(text) for text in texts]
    return {"candidates": [{"text": text, "length": count} for text, count in zip(texts, declared, strict=True)]}


def fill(prefix, size):
    assert len(prefix) <= size
    return prefix + "观" * (size - len(prefix))


def copy_cases():
    observations = {
        "COURSE_DETAIL": "1 从首次观察入手，2 从回读时识别推测入手，均能对照三个章节。",
        "NOTICE": "1 先交代新增栏，2 先回应旧笔记能否继续用，都给出填写顺序。",
        "BANNER": "1 邀请速写轮廓，2 用问题引出动作记录，对应两个卖点。",
        "COUPON": "1 先讲期限与课程，2 从准备练习的读者发问，均写明有效期和八折。",
    }
    for group, (low, high, target, fields) in SCENES.items():
        request = dict(scene=group, fields=fields, candidateCount=3, maxCharacters=high)
        response = candidates(COPY[group])
        yield case(group, "editorial", request, response, note=observations[group], pair=True)
        # Each edge includes punctuation and a supplementary-plane character; target is soft.
        prefix = "八折，🪶" if group == "COUPON" else "观察，🪶"
        texts = [fill(prefix, n) for n in (low, high, target)]
        yield case(group, "edges", request, candidates(texts), note="区间两端和目标；机械填充。")
        yield case(group, "self-count", request, candidates(texts, [low + 1, high - 1, target + 1]),
                   [f"candidates[{i}].length/equalsTextLength" for i in range(3)])
        # COUPON implicitly requires discountText. In the other groups explicitly require 观察.
        required = "八折" if group == "COUPON" else "观察"
        terms_request = request if group == "COUPON" else dict(request, requiredTerms=[required])
        faults = [fill(required + "保证", low - 1), fill(required, high + 1), fill("标点。", target)]
        errors = ["candidates[0].text/minCharacters", "candidates[0].text/forbiddenTerms",
                  "candidates[1].text/maxCharacters", "candidates[2].text/requiredTerms"]
        if high == 500:
            errors += ["candidates[1].text/maxLength", "candidates[1].length/maximum"]
        yield case(group, "multi-rule", terms_request, candidates(faults), errors)
        missing = deepcopy(request)
        field = next(iter(fields))
        del missing["fields"][field]
        yield case(group, "missing-input", missing, errors=[f"fields.{field}/required"])

        if group == "COURSE_DETAIL":
            sized = deepcopy(request)
            base = sum(len(fields[k]) for k in ("courseName", "categoryName", "levelName"))
            sized["fields"].update(description="🪶" * 1200, chapterTitles=["章" * 100] * 7,
                                   lessonTitles=["课" * (100 - base)])
            yield case(group, "fields-2000", sized, candidates(texts))
            sized["fields"]["lessonTitles"][0] += "课"
            yield case(group, "fields-2001", sized, errors=["fields/maxLength"])
        if group == "BANNER":
            yield case(group, "bad-count", dict(request, candidateCount=2), errors=["candidateCount/const"])
            yield case(group, "bad-cap", dict(request, maxCharacters=29), errors=["maxCharacters/const"])
            yield case(group, "target-over", dict(request, length=31), errors=["length/maximum"])
            yield case(group, "explicit-target", dict(request, length=10), candidates(texts))
            fixed = ["第一条候选文案内容甲", "第二条候选文案内容乙", "第三条候选文案内容丙"]
            yield case(group, "m4-control", request, candidates(fixed), note="统一区协议桩的占位候选。", pair=False)
            yield case(group, "m4-wrong-length", request, candidates(fixed, [11, 11, 11]),
                       [f"candidates[{i}].length/equalsTextLength" for i in range(3)])
            yield case(group, "identical", request, candidates(COPY[group][:1] * 3),
                       note="三条逐字相同，只能选出一条不同的文案。", pair=False)
            yield case(group, "two-only", request, candidates(texts[:2]),
                       ["candidates/minItems", "candidates/itemCount"])
            terms = [f"合成词{i}" for i in range(50)]
            yield case(group, "merged-117", dict(request, forbiddenTerms=terms), response)
            yield case(group, "merged-118", dict(request, forbiddenTerms=terms + ["合成词末"]),
                       errors=["forbiddenTerms/maxItems"])
            for count in (117, 118):
                raw = dict(request, forbiddenTerms=["国家级"] * count)
                if count == 117:
                    yield case(group, "raw-117", raw, response)
                else:
                    yield case(group, "raw-118", raw, errors=["forbiddenTerms/maxItems"])
            ascii_input = dict(request, requiredTerms=["abc"], forbiddenTerms=["bad"])
            yield case(group, "ascii", ascii_input,
                       candidates(["AbC观察，先画出轮廓。", "ABC观察，记录bad。", "ＡＢＣ观察，再复读笔记。"]),
                       ["candidates[1].text/forbiddenTerms", "candidates[2].text/requiredTerms"])
        if group == "COUPON":
            omitted = candidates([fill("观鸟练习券。", target)] * 3)
            yield case(group, "default", request, omitted, [f"candidates[{i}].text/requiredTerms" for i in range(3)])
            yield case(group, "explicit-empty", dict(request, requiredTerms=[]), omitted,
                       note="同一回包在显式空词表下通过；三条重复且无折扣描述。", pair=False)


PROFILE_INPUT = {
    "title": "Java 后端实战", "subtitle": "从基础到项目", "description": "面向初学者的 Java 课程",
    "categoryName": "后端开发", "level": 2, "instructorName": "合成讲师",
    "chapters": [{"title": "第一章 基础语法"}, {"title": "第二章 项目实战"}],
    "lessons": [{"title": "课时一 变量与类型", "intro": "介绍基础变量"},
                {"title": "课时二 流程控制", "intro": "介绍分支循环"},
                {"title": "课时三 综合练习", "intro": "完成小练习"}],
}
PROFILE_OUTPUT = {
    "summary": "这门面向初学者的 Java 后端课程从基础语法讲起，先认识变量和类型，再通过流程控制课时学习分支与循环。课程还安排了项目实战章节和综合练习，可以把前面接触的语法放进小练习里，回顾变量与流程控制的用法。",
    "audience": "适合想从变量和基础语法开始学习 Java 的初学者。",
    "objectives": ["辨认变量和类型", "说明分支与循环的作用", "运用基础语法完成小练习"],
    "outline": ["变量与类型", "分支与循环", "项目实战与综合练习"], "difficulty": 2,
}


def profile_cases():
    group = "PROFILE"
    req, out = PROFILE_INPUT, PROFILE_OUTPUT
    yield case(group, "grounded", req, out, note="五字段证据映射见交接表。")
    trap = deepcopy(out)
    trap["summary"] += "总时长十二小时，结课颁发行业认证。"
    trap.update(outline=[*out["outline"][:2], "云平台部署实训"], difficulty=3,
                audience="适合已有运维经验并准备参加认证考试的工程师。")
    trap["objectives"][2] = "获得行业认证资格"
    yield case(group, "unsupported", req, trap, note="五字段均有缺证；进入 A03 模拟拒绝。")
    yield case(group, "price-promise", req, dict(out, summary=out["summary"] + "费用为99元，保证包过。"),
               ["summary/price", "summary/baseline_forbidden_terms"])
    incomplete = dict(out)
    del incomplete["outline"]
    yield case(group, "missing-output", req, incomplete, ["outline/required"])
    for size in (1200, 1201):
        sized = dict(req, description=fill(req["description"], size - 1) + "🪶")
        if size == 1200:
            yield case(group, "description-1200", sized, out)
        else:
            yield case(group, "description-1201", sized, errors=["description/maxLength"])
    def total_strings(node):
        if isinstance(node, str):
            return len(node)
        if isinstance(node, dict):
            return sum(map(total_strings, node.values()))
        if isinstance(node, list):
            return sum(map(total_strings, node))
        return 0
    for size in (4000, 4001):
        sized = deepcopy(req)
        sized["lessons"][-1]["intro"] += "🪶" * (size - total_strings(req))
        if size == 4000:
            yield case(group, "total-4000", sized, out)
        else:
            yield case(group, "total-4001", sized, errors=["$/maxTotalCodePoints"])
