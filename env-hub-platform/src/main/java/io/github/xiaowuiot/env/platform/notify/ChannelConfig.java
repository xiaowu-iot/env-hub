package io.github.xiaowuiot.env.platform.notify;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.platform.common.PlatformError;
import io.swagger.v3.oas.annotations.media.Schema;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * 通知渠道配置：每种渠道一个 record。存库时序列化成 JSON；返回给前端时密钥打码（{@link #masked()}），
 * 修改时前端原样传回打码值表示「不改密钥」（{@link #keepSecrets(ChannelConfig)}）。
 * <p>
 * 沿用旧密钥的前提是地址没变：否则改个地址、保留打码值，就能让平台把看不到的令牌、请求头发到自己的服务器上。
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = ChannelConfig.DingTalk.class, name = "DINGTALK"),
        @JsonSubTypes.Type(value = ChannelConfig.WeCom.class, name = "WECOM"),
        @JsonSubTypes.Type(value = ChannelConfig.Feishu.class, name = "FEISHU"),
        @JsonSubTypes.Type(value = ChannelConfig.Email.class, name = "EMAIL"),
        @JsonSubTypes.Type(value = ChannelConfig.Webhook.class, name = "WEBHOOK")
})
@Schema(description = "渠道配置，type 决定其余字段", discriminatorProperty = "type")
public sealed interface ChannelConfig {

    String MASK = "******";

    @JsonIgnore
    default ChannelType channelType() {
        return switch (this) {
            case DingTalk x -> ChannelType.DINGTALK;
            case WeCom x -> ChannelType.WECOM;
            case Feishu x -> ChannelType.FEISHU;
            case Email x -> ChannelType.EMAIL;
            case Webhook x -> ChannelType.WEBHOOK;
        };
    }

    void validate();

    /** 打码后的副本（地址里的令牌、加签密钥都算密钥）。 */
    ChannelConfig masked();

    /** 新配置里仍是打码值的字段沿用旧配置。 */
    ChannelConfig keepSecrets(ChannelConfig old);

    /**
     * 对所有秘密字段做同一个变换（存库加密、读库解密）：机器人地址、Webhook 地址（令牌在地址里）、加签密钥、
     * Webhook 请求头的值。邮件收件人不算秘密。
     */
    ChannelConfig mapSecrets(UnaryOperator<String> fn);

    /** 要请求的地址，发送前做出站地址检查；邮件没有。 */
    @JsonIgnore
    default String targetUrl() {
        return switch (this) {
            case DingTalk d -> d.webhook();
            case WeCom w -> w.webhook();
            case Feishu f -> f.webhook();
            case Email e -> null;
            case Webhook w -> w.url();
        };
    }

    /**
     * 钉钉自定义机器人。
     *
     * @param webhook   机器人地址（含 access_token）
     * @param secret    加签密钥（SEC 开头），不用加签留空
     * @param atMobiles 要 @ 的手机号
     */
    record DingTalk(String webhook, String secret, List<String> atMobiles, Boolean atAll) implements ChannelConfig {
        public DingTalk {
            atAll = Boolean.TRUE.equals(atAll);
            atMobiles = atMobiles == null ? List.of() : List.copyOf(atMobiles);
        }

        public void validate() {
            requireHttpUrl(webhook);
        }

        public ChannelConfig masked() {
            return new DingTalk(maskQuery(webhook), mask(secret), atMobiles, atAll);
        }

        public ChannelConfig keepSecrets(ChannelConfig old) {
            if (!(old instanceof DingTalk o)) {
                return this;
            }
            String url = keepUrl(webhook, o.webhook, ChannelConfig::maskQuery);
            return new DingTalk(url, keep(secret, o.secret, url.equals(o.webhook)), atMobiles, atAll);
        }

        public ChannelConfig mapSecrets(UnaryOperator<String> fn) {
            return new DingTalk(fn.apply(webhook), fn.apply(secret), atMobiles, atAll);
        }
    }

    /**
     * 企业微信群机器人（地址里带 key，不需要加签）。
     *
     * @param mentionedMobiles 要 @ 的手机号，"@all" 表示所有人
     */
    record WeCom(String webhook, List<String> mentionedMobiles) implements ChannelConfig {
        public WeCom {
            mentionedMobiles = mentionedMobiles == null ? List.of() : List.copyOf(mentionedMobiles);
        }

        public void validate() {
            requireHttpUrl(webhook);
        }

        public ChannelConfig masked() {
            return new WeCom(maskQuery(webhook), mentionedMobiles);
        }

        public ChannelConfig keepSecrets(ChannelConfig old) {
            return old instanceof WeCom o ? new WeCom(keepUrl(webhook, o.webhook, ChannelConfig::maskQuery),
                    mentionedMobiles) : this;
        }

        public ChannelConfig mapSecrets(UnaryOperator<String> fn) {
            return new WeCom(fn.apply(webhook), mentionedMobiles);
        }
    }

    /**
     * 飞书自定义机器人（令牌在地址的最后一段路径里：.../bot/v2/hook/令牌）。
     *
     * @param secret 签名校验密钥，不用留空
     */
    record Feishu(String webhook, String secret) implements ChannelConfig {
        public void validate() {
            requireHttpUrl(webhook);
        }

        public ChannelConfig masked() {
            return new Feishu(maskPathTail(webhook), mask(secret));
        }

        public ChannelConfig keepSecrets(ChannelConfig old) {
            if (!(old instanceof Feishu o)) {
                return this;
            }
            String url = keepUrl(webhook, o.webhook, ChannelConfig::maskPathTail);
            return new Feishu(url, keep(secret, o.secret, url.equals(o.webhook)));
        }

        public ChannelConfig mapSecrets(UnaryOperator<String> fn) {
            return new Feishu(fn.apply(webhook), fn.apply(secret));
        }
    }

    /**
     * 邮件（SMTP 用 spring.mail.* 配置）。
     *
     * @param recipients 收件人
     */
    record Email(List<String> recipients) implements ChannelConfig {
        public Email {
            recipients = recipients == null ? List.of() : List.copyOf(recipients);
        }

        public void validate() {
            if (recipients.isEmpty() || recipients.size() > 50
                    || recipients.stream().anyMatch(r -> r == null || !r.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+"))) {
                throw invalid("platform.notify.badRecipients");
            }
        }

        public ChannelConfig masked() {
            return this;
        }

        public ChannelConfig keepSecrets(ChannelConfig old) {
            return this;
        }

        public ChannelConfig mapSecrets(UnaryOperator<String> fn) {
            return this;
        }
    }

    /**
     * 通用 Webhook：POST JSON。配置了 secret 时带签名头
     * {@code X-VH-Timestamp}（毫秒）和 {@code X-VH-Signature}（HMAC-SHA256(secret, 时间戳 + "." + 请求体) 的十六进制）。
     *
     * @param headers 额外的请求头（值按密钥对待，返回时打码）
     */
    record Webhook(String url, String secret, Map<String, String> headers) implements ChannelConfig {
        public Webhook {
            headers = headers == null ? Map.of() : Map.copyOf(headers);
        }

        public void validate() {
            requireHttpUrl(url);
        }

        public ChannelConfig masked() {
            return new Webhook(maskQuery(url), mask(secret), headers.isEmpty() ? headers : maskValues(headers));
        }

        public ChannelConfig keepSecrets(ChannelConfig old) {
            if (!(old instanceof Webhook o)) {
                return this;
            }
            String target = keepUrl(url, o.url, ChannelConfig::maskQuery);
            boolean same = target.equals(o.url);
            Map<String, String> merged = new LinkedHashMap<>(headers);
            merged.replaceAll((k, v) -> keep(v, o.headers.getOrDefault(k, ""), same));
            return new Webhook(target, keep(secret, o.secret, same), merged);
        }

        public ChannelConfig mapSecrets(UnaryOperator<String> fn) {
            Map<String, String> mapped = new LinkedHashMap<>();
            headers.forEach((k, v) -> mapped.put(k, fn.apply(v)));
            return new Webhook(fn.apply(url), fn.apply(secret), mapped);
        }

        private static Map<String, String> maskValues(Map<String, String> headers) {
            Map<String, String> m = new LinkedHashMap<>();
            headers.forEach((k, v) -> m.put(k, MASK));
            return m;
        }
    }

    private static void requireHttpUrl(String url) {
        try {
            URI uri = URI.create(url == null ? "" : url.trim());
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!(scheme.equals("http") || scheme.equals("https")) || uri.getHost() == null) {
                throw invalid("platform.notify.urlMustBeHttp");
            }
            if (uri.getRawUserInfo() != null) {
                throw invalid("platform.notify.urlNoCredentials");
            }
        } catch (IllegalArgumentException e) {
            throw invalid("platform.notify.urlBad");
        }
    }

    private static String mask(String secret) {
        return secret == null || secret.isBlank() ? secret : MASK;
    }

    /** 查询串（令牌）打码，只保留协议、主机和路径。 */
    private static String maskQuery(String url) {
        if (url == null) {
            return null;
        }
        int q = url.indexOf('?');
        return q < 0 ? url : url.substring(0, q + 1) + MASK;
    }

    /** 最后一段路径（令牌）打码。 */
    private static String maskPathTail(String url) {
        if (url == null) {
            return null;
        }
        int slash = url.lastIndexOf('/');
        return slash < 0 || slash == url.length() - 1 || url.indexOf("://") + 2 == slash ? url
                : url.substring(0, slash + 1) + MASK;
    }

    /** 地址里带打码值：只有和旧地址打码后完全一样（即没改）才沿用旧地址。 */
    private static String keepUrl(String now, String old, UnaryOperator<String> masker) {
        if (now == null || !now.contains(MASK)) {
            return now;
        }
        if (old != null && now.equals(masker.apply(old))) {
            return old;
        }
        throw invalid("platform.notify.urlChanged");
    }

    /** 密钥仍是打码值时沿用旧值；地址改了就不能沿用，必须重新填写。 */
    private static String keep(String now, String old, boolean sameTarget) {
        if (!MASK.equals(now)) {
            return now;
        }
        if (!sameTarget) {
            throw invalid("platform.notify.secretChanged");
        }
        return old;
    }

    private static BizException invalid(String key) {
        return BizException.i18n(PlatformError.NOTIFY_CHANNEL_INVALID, key);
    }
}
