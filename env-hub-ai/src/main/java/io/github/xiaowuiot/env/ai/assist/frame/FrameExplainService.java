package io.github.xiaowuiot.env.ai.assist.frame;

import io.github.xiaowuiot.env.ai.assist.AiNarrator;
import io.github.xiaowuiot.env.ai.assist.Level;
import io.github.xiaowuiot.env.ai.assist.Narration;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 报文解读：规则（{@link FrameExplainer}）逐段拆、逐项查，再交给 {@link AiNarrator} 讲成人话。
 * 解密用的密钥只在这一次调用里用，不进日志、不进结果、不发给模型；发给模型的内容里访问密码也打码。
 */
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class FrameExplainService {

    /** 一次最多解读多长的输入（十六进制的整帧是原长的两倍多） */
    static final int MAX_INPUT = 40_000;

    private final AiNarrator narrator;

    /**
     * @param level            最严重的一项检查
     * @param narrative        讲解：配了模型是模型讲的，否则是规则拼的一段话
     * @param narrativeByModel 讲解是不是模型给的
     */
    public record Explanation(String version, String cn, boolean encrypted, boolean decrypted, Level level,
                              List<FrameExplainer.Segment> segments, List<FrameExplainer.Check> checks,
                              String narrative, boolean narrativeByModel) {
    }

    /** 发给讲解的事实：访问密码打码，其他同结果。 */
    public record Facts(String version, String cn, boolean encrypted, boolean decrypted,
                        List<FrameExplainer.Segment> segments, List<FrameExplainer.Check> checks) {
    }

    public Explanation explain(String frame, String version, String key) {
        if (frame == null || frame.isBlank()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "ai.frame.inputRequired");
        }
        if (frame.length() > MAX_INPUT) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "ai.frame.inputTooLong", MAX_INPUT);
        }
        FrameExplainer.Result r = FrameExplainer.explain(frame, version, key);
        Facts facts = new Facts(r.version(), r.cn(), r.encrypted(), r.decrypted(), masked(r.segments()), r.checks());
        Narration n = Narration.of(narrator, AiNarrator.EXPLAIN_FRAME, facts, Messages.locale(), () -> ruleText(r));
        return new Explanation(r.version(), r.cn(), r.encrypted(), r.decrypted(), r.level(), r.segments(), r.checks(),
                n.text(), n.byModel());
    }

    static List<FrameExplainer.Segment> masked(List<FrameExplainer.Segment> segments) {
        return segments.stream().map(s -> "PW".equals(s.name())
                ? new FrameExplainer.Segment(s.name(), "PW=" + FrameExplainer.MASK, null, s.note(), s.level()) : s).toList();
    }

    /** 没有模型时的讲解：版本和命令一句，再列出错误和提醒。 */
    static String ruleText(FrameExplainer.Result r) {
        List<FrameExplainer.Check> errors = r.checks().stream().filter(c -> c.level() == Level.ERROR).toList();
        List<FrameExplainer.Check> warns = r.checks().stream().filter(c -> c.level() == Level.WARN).toList();
        StringBuilder sb = new StringBuilder();
        if (r.version() != null) {
            String cnName = r.cn() == null ? null : FrameExplainer.cnName(r.cn());
            sb.append(Messages.get("ai.frame.summary.head", r.version(), r.cn() == null ? "-" : r.cn(),
                    cnName == null ? "" : cnName));
        }
        if (errors.isEmpty() && warns.isEmpty()) {
            sb.append(Messages.get("ai.frame.summary.ok"));
            return sb.toString();
        }
        sb.append(Messages.get("ai.frame.summary.problems", errors.size(), warns.size()));
        int i = 1;
        for (FrameExplainer.Check c : errors) {
            sb.append('\n').append(i++).append(". ").append(c.message());
        }
        for (FrameExplainer.Check c : warns) {
            sb.append('\n').append(i++).append(". ").append(c.message());
        }
        return sb.toString();
    }
}
