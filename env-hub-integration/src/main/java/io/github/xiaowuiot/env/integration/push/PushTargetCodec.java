package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import io.github.xiaowuiot.env.core.event.EventType;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.env.integration.IntegrationError;
import io.github.xiaowuiot.env.integration.support.SecretCipher;
import io.github.xiaowuiot.env.integration.support.SiteScope;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.ZoneId;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * 推送配置在实体（存库的 JSON 文本、加密的秘密字段）和领域对象之间的转换，集中在一处，
 * 免得加解密、JSON 读写散落在服务和运行时里。
 */
@Component
@ConditionalOnHubRole(HubRole.INTEGRATION)
@RequiredArgsConstructor
public class PushTargetCodec {

    private static final TypeReference<List<FilterCondition>> FILTERS = new TypeReference<>() {
    };

    private final JsonMapper json;
    /** 旧数据（{@code enc:v1:}，早期的 integration.key）只读不写 */
    private final SecretCipher legacy;
    private final SecretFields secrets;
    /** 业务时区：模板没指定时区时，按它格式化时间。 */
    private final ZoneId zone;

    /** 存库：秘密字段用主密钥加密（{@code enc:v2:}），附加认证数据绑定这个目标的行 ID。 */
    public String write(PushTargetConfig config, long targetId) {
        return json.writeValueAsString(config.mapSecrets(v -> v == null || v.isEmpty() ? v
                : secrets.seal(SecretField.PUSH_TARGET_SECRET, targetId, v)));
    }

    /** 读库：秘密字段解密成明文，只给投递器用。早期的 {@code enc:v1:} 用旧的 integration.key 解，启动后由 {@link PushSecretUpgrade} 转成新格式。 */
    public PushTargetConfig read(PushTarget target) {
        long id = target.getId();
        return readStored(target.getConfig()).mapSecrets(v -> {
            if (v == null || v.isEmpty()) {
                return v;
            }
            if (SecretFields.isLegacy(v)) {
                return legacy.decrypt(v);
            }
            return v.startsWith("enc:") ? secrets.open(SecretField.PUSH_TARGET_SECRET, id, v) : v;
        });
    }

    /** 读库但不解密，再打码：给接口返回。 */
    public PushTargetConfig masked(PushTarget target) {
        return readStored(target.getConfig()).mapSecrets(SecretCipher::mask);
    }

    private PushTargetConfig readStored(String text) {
        try {
            return json.readValue(text, PushTargetConfig.class);
        } catch (JacksonException e) {
            throw BizException.i18n(IntegrationError.INVALID_CONFIG, "push.target.corrupt",
                    String.valueOf(e.getOriginalMessage()));
        }
    }

    public String writeFilters(List<FilterCondition> filters) {
        return filters == null || filters.isEmpty() ? null : json.writeValueAsString(filters);
    }

    public List<FilterCondition> readFilters(String text) {
        return text == null || text.isBlank() ? List.of() : json.readValue(text, FILTERS);
    }

    public String writeTemplate(PushTemplate template) {
        return template == null || template.isStandard() ? null : json.writeValueAsString(template);
    }

    public PushTemplate readTemplate(String text) {
        return text == null || text.isBlank() ? new PushTemplate(List.of()) : json.readValue(text, PushTemplate.class);
    }

    /** 编译模板：时间按业务时区格式化（模板自己指定了时区的除外）。 */
    public UnaryOperator<Map<String, Object>> compileTemplate(PushTemplate template) {
        return template == null ? UnaryOperator.identity() : template.compile(zone);
    }

    public static Set<EventType> parseTypes(String codes) {
        if (codes == null || codes.isBlank()) {
            return Set.of();
        }
        Set<EventType> set = EnumSet.noneOf(EventType.class);
        Arrays.stream(codes.split(",")).map(String::trim).filter(s -> !s.isEmpty()).map(EventType::ofCode)
                .forEach(set::add);
        return set;
    }

    public static String formatTypes(Set<EventType> types) {
        return types.stream().sorted().map(EventType::code).collect(Collectors.joining(","));
    }

    /** 因子编码：逗号分隔，区分大小写（标准里的编码有大小写之分）。 */
    public static Set<String> parseFactors(String text) {
        if (text == null || text.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(text.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    public static String formatFactors(Set<String> factors) {
        return factors == null || factors.isEmpty() ? null : String.join(",", factors);
    }

    public static Set<HubEvent.Period> parsePeriods(String text) {
        if (text == null || text.isBlank()) {
            return Set.of();
        }
        Set<HubEvent.Period> set = EnumSet.noneOf(HubEvent.Period.class);
        Arrays.stream(text.split(",")).map(String::trim).filter(s -> !s.isEmpty())
                .map(s -> HubEvent.Period.valueOf(s.toUpperCase(Locale.ROOT))).forEach(set::add);
        return set;
    }

    public static String formatPeriods(Set<HubEvent.Period> periods) {
        return periods == null || periods.isEmpty() ? null
                : periods.stream().sorted().map(Enum::name).collect(Collectors.joining(","));
    }

    public SubscriptionIndex.Compiled compile(PushSubscription s) {
        return new SubscriptionIndex.Compiled(s.getId(), s.getName(), s.getTargetId(), parseTypes(s.getEventTypes()),
                scope(s), Set.copyOf(parseFactors(s.getFactorCodes())), parsePeriods(s.getPeriods()),
                SubscriptionIndex.allOf(readFilters(s.getFilters())), compileTemplate(readTemplate(s.getTemplate())));
    }

    public static SiteScope scope(PushSubscription s) {
        return SiteScope.of(s.getScopeType(), s.getScopeIds(), s.isIncludeUnregistered());
    }

    public JsonMapper json() {
        return json;
    }
}
