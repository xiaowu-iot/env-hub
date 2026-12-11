package io.github.xiaowuiot.env.platform.alarm;

import io.github.xiaowuiot.env.core.common.BizException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 规则参数：按类型的定义补默认值、校验；给前端的表单定义齐全。
 */
class RuleParamsTest {

    @Test
    void defaultsFilled() {
        RuleParams p = RuleParams.normalize(RuleType.OVER_LIMIT, Map.of("period", "hour"));
        assertThat(p.text("period")).isEqualTo("HOUR");
        assertThat(p.text("direction")).isEqualTo("BOTH");
        assertThat(p.integer("consecutive")).isZero();
        assertThat(p.autoClose()).isFalse();
        assertThat(RuleParams.normalize(RuleType.KEY_EXPIRING, null).autoClose()).isTrue();
        RuleParams jump = RuleParams.normalize(RuleType.JUMP, Map.of("percent", "50.5"));
        assertThat(jump.decimal("percent")).isEqualByComparingTo("50.5");
        assertThat(jump.decimal("minBase")).isEqualByComparingTo(BigDecimal.ZERO);
        assertThat(RuleParams.normalize(RuleType.OFFLINE, Map.of("minutes", 5.0)).integer("minutes")).isEqualTo(5);
        assertThat(RuleParams.normalize(RuleType.CONSTANT, Map.of("ignoreZero", "false")).bool("ignoreZero"))
                .isFalse();
    }

    @Test
    void invalidRejected() {
        assertThatThrownBy(() -> RuleParams.normalize(RuleType.OFFLINE, Map.of("nope", 1)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> RuleParams.normalize(RuleType.OFFLINE, Map.of("minutes", 0)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> RuleParams.normalize(RuleType.OFFLINE, Map.of("minutes", 1.5)))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> RuleParams.normalize(RuleType.OFFLINE, Map.of("minutes", "abc")))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> RuleParams.normalize(RuleType.OFFLINE, Map.of("basis", "SOMETHING")))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> RuleParams.normalize(RuleType.OVER_LIMIT, Map.of("period", "DAY")))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> RuleParams.normalize(RuleType.CONSTANT, Map.of("ignoreZero", "maybe")))
                .isInstanceOf(BizException.class);
        // 库里存坏了的按默认值
        assertThat(RuleParams.lenient(RuleType.OFFLINE, Map.of("minutes", -1)).integer("minutes")).isEqualTo(30);
    }

    @Test
    void typeViewsForForm() {
        var views = RuleType.views();
        assertThat(views).extracting(RuleType.TypeView::type).containsExactly("OVER_LIMIT", "OFFLINE",
                "FLAG_ABNORMAL", "CONSTANT", "JUMP", "KEY_EXPIRING", "FORWARD_DOWN", "MISSING");
        RuleType.TypeView over = views.getFirst();
        assertThat(over.name()).isNotBlank().isNotEqualTo("OVER_LIMIT");
        RuleType.ParamView period = over.params().getFirst();
        assertThat(period.key()).isEqualTo("period");
        assertThat(period.type()).isEqualTo(RuleType.ParamType.PERIOD);
        assertThat(period.options()).extracting(RuleType.OptionView::value).containsExactly("RTD", "MINUTE", "HOUR");
        assertThat(period.options()).allSatisfy(o -> assertThat(o.label()).isNotEqualTo(o.value()));
        assertThat(period.defaultValue()).isEqualTo("RTD");
        views.forEach(v -> v.params().forEach(p -> {
            assertThat(p.label()).as(v.type() + "." + p.key()).isNotEqualTo(p.key());
            if (p.type() == RuleType.ParamType.NUMBER) {
                assertThat(p.min()).isNotNull();
                assertThat(p.max()).isNotNull();
            }
        }));
        RuleType.ParamView minutes = views.get(1).params().getFirst();
        assertThat(minutes.min()).isEqualByComparingTo("1");
        assertThat(minutes.defaultValue()).isEqualTo(30);
    }
}
