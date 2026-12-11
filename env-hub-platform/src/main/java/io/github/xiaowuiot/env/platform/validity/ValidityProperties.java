package io.github.xiaowuiot.env.platform.validity;

import io.github.xiaowuiot.env.platform.validity.rule.CorrectionRules;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 数据完整性配置 {@code eh.validity.*}。
 */
@Data
@ConfigurationProperties(prefix = "eh.validity")
public class ValidityProperties {

    /** 一个小时过去多少分钟还没有小时数据才算缺数（现场机一般在整点后几分钟内上传上一小时的数据） */
    private int graceMinutes = 20;
    /** 后台每 10 分钟补算最近多少小时 */
    private int recalcHours = 48;
    /** 废气小时数据至少要几个有效分钟数据（附录 G.3 b）是 45 个），0 表示不按分钟数据判定 */
    private int gasMinValidMinutes = 45;
    /** 富氧燃烧的站点 ID：表 G.2「非富氧燃烧时氧含量 &gt; 25% 无效」对它们不适用 */
    private Set<Long> oxygenEnrichedSites = new HashSet<>();
    /**
     * 补充的修正规则：废水按 HJ 356 等规定（212 没给数值，不内置），废气补充表 14 没列的项目（检出限的一半）。
     * 同一个因子和表 14 都有的，以配置的为准。
     */
    private List<CorrectionRule> correctionRules = new ArrayList<>();

    /**
     * 一条修正规则：值落在（controlLimit, 0] 内、或低于检出限时修正为 correctedValue（不填取检出限的一半）。
     */
    @Data
    public static class CorrectionRule {
        /** WATER 废水 / GAS 废气 */
        private String kind;
        private String factorCode;
        /** 控制限（不含），不填表示不限 */
        private BigDecimal controlLimit;
        /** 检出限，不填只修正负值、零值 */
        private BigDecimal detectionLimit;
        private BigDecimal correctedValue;
    }

    /** 表 14 加上配置的规则。 */
    public CorrectionRules corrections() {
        Map<String, CorrectionRules.Rule> gas = new HashMap<>();
        Map<String, CorrectionRules.Rule> water = new HashMap<>();
        for (CorrectionRule r : correctionRules) {
            if (r.getFactorCode() == null || r.getFactorCode().isBlank()) {
                continue;
            }
            CorrectionRules.Rule rule = new CorrectionRules.Rule(r.getControlLimit(), r.getDetectionLimit(),
                    r.getCorrectedValue());
            String kind = r.getKind() == null ? "" : r.getKind().trim().toUpperCase(Locale.ROOT);
            ("GAS".equals(kind) ? gas : water).put(r.getFactorCode().trim(), rule);
        }
        return new CorrectionRules(gas, water);
    }
}
