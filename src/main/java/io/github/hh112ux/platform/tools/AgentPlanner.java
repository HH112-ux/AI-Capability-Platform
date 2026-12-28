package io.github.hh112ux.platform.tools;

import java.util.List;
import java.util.Locale;

import org.springframework.stereotype.Component;

/** Deterministic offline model. Its decisions are untrusted until checked against the live grants. */
@Component
class AgentPlanner {
    record Decision(String tool, String intent, String rationale) {}

    Decision choose(String goal, String observation, boolean checked, List<String> available) {
        String request = goal.toLowerCase(Locale.ROOT);
        if (request.contains("写入") || request.contains("write")) {
            return new Decision("WRITE", "写入", "目标要求直接写入，超出离线工具范围");
        }
        if ((request.contains("大写") || request.contains("uppercase"))
                && !observation.equals(observation.toUpperCase(Locale.ROOT))) {
            return new Decision("agent-normalize", "规范化", "当前观测值仍含小写字符");
        }
        if (!checked && (request.contains("核对") || request.contains("check"))) {
            return new Decision("agent-check", "核对", "核对当前文本与只读回显是否一致");
        }
        if (request.contains("审批") || request.contains("review")) {
            return new Decision("agent-review", "提交草稿", "当前文本需具名审批才可作为结果返回");
        }
        if (checked || request.contains("大写") || request.contains("uppercase")) {
            return new Decision("DONE", "完成", "最近一次观测已满足目标");
        }
        if (available.contains("agent-check")) {
            return new Decision("agent-check", "核对", "未指定转换，保守核对输入");
        }
        return new Decision("NONE", "停止", "没有适用的只读核对工具");
    }
}
