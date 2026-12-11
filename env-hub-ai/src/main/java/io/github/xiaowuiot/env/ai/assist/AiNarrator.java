package io.github.xiaowuiot.env.ai.assist;

import java.util.Locale;
import java.util.Optional;

/**
 * 把规则得出的结论讲成人话；没配模型或模型失败时返回 empty，调用方用规则文案。
 * <p>
 * 结论由规则算出（报文解读、接入诊断、数据异常研判、运维值守），这里只负责组织语言，不参与判断。
 * 传进来的 facts 已经去掉了访问密码、密钥（PW、NewPW、NewSK、解密用的 key），实现可以直接序列化发给模型。
 * <p>
 * 默认是规则模式（{@link RuleNarrator}，总是 empty）；配了模型的实现注册成 Bean 后替换它。
 */
public interface AiNarrator {

    /** 报文解读：facts 是逐段解析和校验结论 */
    String EXPLAIN_FRAME = "explain-frame";
    /** 接入诊断：facts 是诊断结论、原因和证据 */
    String DIAGNOSE = "diagnose";
    /** 数据异常研判：facts 是倾向、理由和证据 */
    String ANOMALY = "anomaly";
    /** 运维值守：facts 是本次巡检的汇总和发现 */
    String PATROL = "patrol";

    /**
     * @param task   任务类型，见本接口的常量
     * @param facts  规则结论（可序列化成 JSON 的对象），不含密码、密钥
     * @param locale 讲解用的语言
     * @return 讲解文字；没配模型、模型失败、不想讲时返回 empty
     */
    Optional<String> narrate(String task, Object facts, Locale locale);
}
