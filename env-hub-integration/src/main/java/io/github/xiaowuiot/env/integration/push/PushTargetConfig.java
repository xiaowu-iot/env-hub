package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.i18n.Messages;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.integration.IntegrationError;
import io.github.xiaowuiot.env.integration.support.SecretCipher;

import java.net.URI;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * 推送目标的配置。封闭层次：新增一种目标 = 加一个 record 进 permits + 写一个投递器，
 * 编译器会在 {@code DelivererFactory} 的 switch 里提示补上。
 * <p>
 * JSON 里用 {@code type} 区分：{@code webhook} / {@code mqtt} / {@code kafka}。秘密字段（密钥、口令、Webhook 的请求头值、
 * Webhook 地址里的查询串）加密存库，接口返回打码值；保存时传回打码值或空表示不改。
 * <p>
 * 换了地址（{@link #endpoint()}：主机、端口、协议）时不能沿用库里的秘密：秘密「只写不读」，沿用等于把看不到的秘密发给新地址，
 * 所以这时打码值要求重新填写（{@code keepSecretsFrom} 抛 400）。
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
        @JsonSubTypes.Type(value = PushTargetConfig.Webhook.class, name = PushTargetConfig.Webhook.TYPE),
        @JsonSubTypes.Type(value = PushTargetConfig.Mqtt.class, name = PushTargetConfig.Mqtt.TYPE),
        @JsonSubTypes.Type(value = PushTargetConfig.Kafka.class, name = PushTargetConfig.Kafka.TYPE)
})
public sealed interface PushTargetConfig {

    /** 类型编码，和 JSON 的 type 一致。 */
    String typeCode();

    /** 投递超时（毫秒），紧凑构造器里已填默认值，不会为空。 */
    Integer timeoutMs();

    /** 对所有秘密字段做同一个变换：加密、解密、打码。 */
    PushTargetConfig mapSecrets(UnaryOperator<String> fn);

    /**
     * 表单里没改的秘密字段（空或打码值）沿用旧配置。类型变了就不沿用；地址变了还有要沿用的秘密时抛 400，要求重新填写。
     */
    PushTargetConfig keepSecretsFrom(PushTargetConfig previous);

    /** 投递地址（协议、主机、端口），用来判断「换没换地址」。 */
    String endpoint();

    /** 保存前校验，不合法抛 {@code BizException}。 */
    void validate();

    // ======================= Webhook =======================

    /**
     * HTTP 回调。
     *
     * @param url       接收地址，http / https；查询串（常带 {@code ?token=}）按秘密处理，不能带账号密码
     * @param headers   附加请求头（比如对方要求的 token），值都按秘密处理
     * @param secret    HMAC-SHA256 签名密钥，空表示不签名
     * @param timeoutMs 超时
     * @param batch     批量模式：一次 POST 一个 JSON 数组
     * @param batchSize 批量模式下一次最多几条
     */
    record Webhook(String url, Map<String, String> headers, String secret, Integer timeoutMs, Boolean batch,
                   Integer batchSize) implements PushTargetConfig {

        public static final String TYPE = "webhook";

        public Webhook {
            headers = cleanMap(headers);
            timeoutMs = timeoutMs == null || timeoutMs <= 0 ? 5_000 : timeoutMs;
            // 表单里没传按不批量（JSON 里缺省的开关不能当成 null 报错）
            batch = batch != null && batch;
            batchSize = batchSize == null || batchSize <= 0 ? 50 : batchSize;
        }

        @Override
        public String typeCode() {
            return TYPE;
        }

        @Override
        public PushTargetConfig mapSecrets(UnaryOperator<String> fn) {
            Map<String, String> mapped = new LinkedHashMap<>();
            headers.forEach((k, v) -> mapped.put(k, fn.apply(v)));
            return new Webhook(UrlQuery.map(url, fn), mapped, fn.apply(secret), timeoutMs, batch, batchSize);
        }

        @Override
        public PushTargetConfig keepSecretsFrom(PushTargetConfig previous) {
            if (!(previous instanceof Webhook old)) {
                return this;
            }
            boolean same = endpoint().equals(old.endpoint());
            Map<String, String> merged = new LinkedHashMap<>();
            headers.forEach((k, v) -> merged.put(k, keep(v, old.headers.get(k), same)));
            String fullUrl = url;
            String oldQuery = UrlQuery.query(old.url);
            if (SecretCipher.MASK.equals(UrlQuery.query(url)) && oldQuery != null && !oldQuery.isEmpty()) {
                if (!same) {
                    throw secretAgain();
                }
                fullUrl = UrlQuery.base(url) + "?" + oldQuery;
            }
            return new Webhook(fullUrl, merged, keep(secret, old.secret, same), timeoutMs, batch, batchSize);
        }

        @Override
        public String endpoint() {
            return UrlQuery.endpoint(url);
        }

        @Override
        public void validate() {
            URI uri = parseUri(url, Messages.get("push.what.webhookUrl"));
            if (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme())) {
                throw invalid(Messages.get("push.config.webhookScheme"));
            }
            if (uri.getRawUserInfo() != null) {
                throw invalid(Messages.get("push.config.webhookUserInfo"));
            }
            if (batchSize > 1000) {
                throw invalid(Messages.get("push.config.batchSize"));
            }
        }
    }

    // ======================= MQTT =======================

    /**
     * MQTT 3.1.1 发布。
     *
     * @param brokerUrl     如 {@code tcp://broker:1883}、{@code ssl://broker:8883}
     * @param clientId      客户端 ID，空则自动生成（同一个 broker 上不能重复）
     * @param username      账号
     * @param password      口令
     * @param topicTemplate 主题模板，可用 {@code {mn}}、{@code {type}}、{@code {siteId}}，
     *                      默认 {@code eh/{mn}/{type}}
     * @param qos           0 / 1 / 2，默认 1
     * @param retained      是否保留消息
     * @param timeoutMs     连接和发布超时
     */
    record Mqtt(String brokerUrl, String clientId, String username, String password, String topicTemplate,
                Integer qos, Boolean retained, Integer timeoutMs) implements PushTargetConfig {

        public static final String TYPE = "mqtt";
        public static final String DEFAULT_TOPIC = "eh/{mn}/{type}";

        public Mqtt {
            topicTemplate = topicTemplate == null || topicTemplate.isBlank() ? DEFAULT_TOPIC : topicTemplate.trim();
            qos = qos == null ? 1 : qos;
            retained = retained != null && retained;
            timeoutMs = timeoutMs == null || timeoutMs <= 0 ? 10_000 : timeoutMs;
        }

        @Override
        public String typeCode() {
            return TYPE;
        }

        @Override
        public PushTargetConfig mapSecrets(UnaryOperator<String> fn) {
            return new Mqtt(brokerUrl, clientId, username, fn.apply(password), topicTemplate, qos, retained, timeoutMs);
        }

        @Override
        public PushTargetConfig keepSecretsFrom(PushTargetConfig previous) {
            if (!(previous instanceof Mqtt old)) {
                return this;
            }
            return new Mqtt(brokerUrl, clientId, username,
                    keep(password, old.password, endpoint().equals(old.endpoint())), topicTemplate, qos, retained,
                    timeoutMs);
        }

        @Override
        public String endpoint() {
            return UrlQuery.endpoint(brokerUrl);
        }

        @Override
        public void validate() {
            URI uri = parseUri(brokerUrl, Messages.get("push.what.mqttUrl"));
            String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!scheme.equals("tcp") && !scheme.equals("ssl") && !scheme.equals("ws") && !scheme.equals("wss")) {
                throw invalid(Messages.get("push.config.mqttScheme"));
            }
            if (qos < 0 || qos > 2) {
                throw invalid(Messages.get("push.config.qos"));
            }
            if (topicTemplate.contains("#") || topicTemplate.contains("+")) {
                throw invalid(Messages.get("push.config.topicWildcard"));
            }
        }
    }

    // ======================= Kafka =======================

    /**
     * Kafka 生产者。消息键用 MN：同一台数采仪的消息落在同一个分区，分区内有序。
     *
     * @param bootstrapServers 如 {@code host1:9092,host2:9092}
     * @param topic            主题
     * @param properties       额外的生产者参数（SASL、压缩……），含 password / secret / jaas 的键视为秘密
     * @param timeoutMs        单批发送超时
     */
    record Kafka(String bootstrapServers, String topic, Map<String, String> properties, Integer timeoutMs)
            implements PushTargetConfig {

        public static final String TYPE = "kafka";

        public Kafka {
            properties = cleanMap(properties);
            timeoutMs = timeoutMs == null || timeoutMs <= 0 ? 15_000 : timeoutMs;
        }

        @Override
        public String typeCode() {
            return TYPE;
        }

        @Override
        public PushTargetConfig mapSecrets(UnaryOperator<String> fn) {
            Map<String, String> mapped = new LinkedHashMap<>();
            properties.forEach((k, v) -> mapped.put(k, secretKey(k) ? fn.apply(v) : v));
            return new Kafka(bootstrapServers, topic, mapped, timeoutMs);
        }

        @Override
        public PushTargetConfig keepSecretsFrom(PushTargetConfig previous) {
            if (!(previous instanceof Kafka old)) {
                return this;
            }
            boolean same = endpoint().equals(old.endpoint());
            Map<String, String> merged = new LinkedHashMap<>();
            properties.forEach((k, v) -> merged.put(k, secretKey(k) ? keep(v, old.properties.get(k), same) : v));
            return new Kafka(bootstrapServers, topic, merged, timeoutMs);
        }

        /** 地址集合：顺序、大小写、空格不同算同一个。 */
        @Override
        public String endpoint() {
            if (bootstrapServers == null) {
                return "";
            }
            return Arrays.stream(bootstrapServers.split(",")).map(s -> s.trim().toLowerCase(Locale.ROOT))
                    .filter(s -> !s.isEmpty()).sorted().collect(Collectors.joining(","));
        }

        @Override
        public void validate() {
            if (bootstrapServers == null || bootstrapServers.isBlank()) {
                throw invalid(Messages.get("push.config.kafkaServers"));
            }
            if (topic == null || !topic.matches("[A-Za-z0-9._-]{1,249}")) {
                throw invalid(Messages.get("push.config.kafkaTopic"));
            }
            for (String key : properties.keySet()) {
                if (forbiddenKey(key)) {
                    throw invalid(Messages.get("push.config.kafkaProp", key));
                }
            }
        }

        /**
         * 不允许从后台配置的生产者参数：类名参数能让生产者实例化类路径上的任意类，{@code config.providers}
         * 和 OAuth 的 {@code *.url} 能读本机文件、访问任意地址，地址和序列化器由平台自己决定。
         */
        static boolean forbiddenKey(String key) {
            String k = key.trim().toLowerCase(Locale.ROOT);
            return k.endsWith(".class") || k.endsWith(".classes") || k.endsWith(".url") || k.startsWith("config.providers")
                    || FORBIDDEN_KEYS.contains(k);
        }

        private static final Set<String> FORBIDDEN_KEYS = Set.of("bootstrap.servers", "client.id",
                "key.serializer", "value.serializer", "metric.reporters");

        static boolean secretKey(String key) {
            String k = key.toLowerCase(Locale.ROOT);
            return k.contains("password") || k.contains("secret") || k.contains("jaas");
        }
    }

    // ======================= 工具 =======================

    /**
     * 一个秘密字段的取值：填了新值用新值；没改（空或打码）时沿用旧值，但地址变了还有旧值可沿用就要求重新填写。
     */
    private static String keep(String value, String old, boolean sameEndpoint) {
        if (!SecretCipher.unchanged(value)) {
            return value;
        }
        if (old == null || old.isEmpty()) {
            return old;
        }
        if (!sameEndpoint) {
            throw secretAgain();
        }
        return old;
    }

    private static BizException secretAgain() {
        return invalid(Messages.get("push.config.secretAgain"));
    }

    /** Webhook 地址的查询串（秘密部分）和其余部分（可以显示）。 */
    final class UrlQuery {

        private UrlQuery() {
        }

        /** 问号后面的部分；没有问号返回 null。 */
        static String query(String url) {
            if (url == null) {
                return null;
            }
            int q = url.indexOf('?');
            return q < 0 ? null : url.substring(q + 1);
        }

        static String base(String url) {
            int q = url == null ? -1 : url.indexOf('?');
            return q < 0 ? url : url.substring(0, q);
        }

        /** 只对查询串做变换（加密、解密、打码），其余原样。 */
        static String map(String url, UnaryOperator<String> fn) {
            String query = query(url);
            if (query == null || query.isEmpty()) {
                return url;
            }
            return base(url) + "?" + fn.apply(query);
        }

        /** 协议 + 主机 + 端口（小写），解析不了就用原文。 */
        static String endpoint(String url) {
            if (url == null) {
                return "";
            }
            try {
                URI uri = URI.create(base(url).trim());
                String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
                String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
                return scheme + "://" + host + ":" + uri.getPort();
            } catch (IllegalArgumentException e) {
                return url.trim();
            }
        }
    }

    private static Map<String, String> cleanMap(Map<String, String> map) {
        if (map == null || map.isEmpty()) {
            return Map.of();
        }
        Map<String, String> clean = new LinkedHashMap<>();
        map.forEach((k, v) -> {
            if (k != null && !k.isBlank() && v != null) {
                clean.put(k.trim(), v);
            }
        });
        return java.util.Collections.unmodifiableMap(clean);
    }

    private static URI parseUri(String value, String what) {
        if (value == null || value.isBlank()) {
            throw invalid(Messages.get("push.config.empty", what));
        }
        try {
            URI uri = URI.create(value.trim());
            if (uri.getHost() == null) {
                throw invalid(Messages.get("push.config.noHost", what, value));
            }
            return uri;
        } catch (IllegalArgumentException e) {
            throw invalid(Messages.get("push.config.badUrl", what, value));
        }
    }

    private static BizException invalid(String message) {
        return new BizException(IntegrationError.INVALID_CONFIG, message);
    }
}
