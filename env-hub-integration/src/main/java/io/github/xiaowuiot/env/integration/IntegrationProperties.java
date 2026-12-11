package io.github.xiaowuiot.env.integration;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 平台互联配置 {@code eh.integration.*}。默认值写在这里，{@code application.yml} 只在需要改时出现。
 */
@Data
@ConfigurationProperties(prefix = "eh.integration")
public class IntegrationProperties {

    private Push push = new Push();
    private OpenApi openApi = new OpenApi();
    private Outbound outbound = new Outbound();
    private Forward forward = new Forward();

    /**
     * 对外连接（推送目标、HJ 212 转发的上级平台）允许去哪些地址，防止被配置成去连内网（SSRF）。
     * 检查的是域名解析后的地址。上游就在内网时按需放行，优先用 {@code allow-cidrs} 只放具体网段。
     */
    @Data
    public static class Outbound {
        /** 允许连本机回环地址（127.0.0.0/8、::1）。 */
        private boolean allowLoopback = false;
        /** 允许连链路本地地址（169.254.0.0/16、fe80::/10，云厂商元数据接口就在这里）。 */
        private boolean allowLinkLocal = false;
        /**
         * 允许连内网地址（10/8、172.16/12、192.168/16、100.64/10、fc00::/7）。
         * 默认允许：平台多是私有化部署，推送 / 转发的目标通常就在单位内网，且只有管理员能配置目标。
         * 部署在公有云、和其他内部系统同网段时建议关掉，再用 allow-cidrs 精确放行。
         */
        private boolean allowPrivate = true;
        /** 额外放行的地址段（如 {@code 10.1.2.0/24}），优先于上面三项。 */
        private List<String> allowCidrs = new ArrayList<>();
        /** 一律禁止的地址段，优先级最高。 */
        private List<String> denyCidrs = new ArrayList<>();
    }

    @Data
    public static class Push {
        /** 推送中心总开关。 */
        private boolean enabled = true;
        /** 推送中心在事件总线上的分区数（并发处理数）。 */
        private int busPartitions = 4;
        /** 事件总线上每个分区的队列容量。 */
        private int busCapacity = 16_384;
        /** 每个目标的内存队列容量，满了之后新消息直接落 outbox。 */
        private int queueCapacity = 10_000;
        /** 内存里就地重试的次数，用完还失败就落 outbox 按退避继续重试。 */
        private int inlineRetries = 2;
        /** 总投递次数上限（目标没单独配置时），超过进死信。 */
        private int maxAttempts = 10;
        /** 退避起点。 */
        private Duration backoffInitial = Duration.ofSeconds(1);
        /** 退避上限。 */
        private Duration backoffMax = Duration.ofMinutes(10);
        /** 连续失败多少次熔断。 */
        private int breakerFailureThreshold = 5;
        /** 熔断后第一次暂停多久再探测，之后每次翻倍。 */
        private Duration breakerOpenDuration = Duration.ofSeconds(30);
        /** 熔断暂停的上限。 */
        private Duration breakerMaxOpenDuration = Duration.ofMinutes(5);
        /** Webhook 批量模式一次最多几条。 */
        private int webhookMaxBatch = 100;
        /** 每个目标保留最近多少条失败明细。 */
        private int recentFailures = 50;
        /** 分钟统计保留天数。 */
        private int statsRetentionDays = 7;
        /** 多久查一次 outbox 里到期待重发的消息。 */
        private Duration outboxPollInterval = Duration.ofSeconds(5);
        /** 每次从 outbox 取多少条。 */
        private int outboxBatch = 200;
        /** 取出的 outbox 记录被本节点占用多久（集群下防止多个节点重复发送）。 */
        private Duration outboxLease = Duration.ofMinutes(2);
        /** 落 outbox 的异步写队列容量。 */
        private int outboxWriterCapacity = 50_000;
        /** 按时段补推一次最长几天。 */
        private int replayMaxDays = 31;
        /** 按时段补推一次最多推几条，超过截断。 */
        private int replayMaxMessages = 50_000;
        /**
         * 允许的 Kafka 集群地址（host:port，和目标里 bootstrapServers 写的一致，不区分大小写）。Kafka 客户端会按 broker
         * 返回的元数据去连别的地址，这一步挂不上出站检查，所以 Kafka 目标只能连管理员在配置里列出的集群；空表示不允许 Kafka 目标。
         */
        private List<String> kafkaAllowedServers = new ArrayList<>();
    }

    @Data
    public static class OpenApi {
        /** 令牌默认限流（每分钟请求数），令牌上可以单独设置 */
        private int defaultRateLimit = 600;
    }

    /** HJ 212 转发 {@code eh.integration.forward.*}。 */
    @Data
    public static class Forward {
        /** 转发总开关。 */
        private boolean enabled = true;
        /** 连接上级平台的超时。 */
        private Duration connectTimeout = Duration.ofSeconds(5);
        /** 断线重连的退避起点。 */
        private Duration reconnectInitial = Duration.ofSeconds(2);
        /** 断线重连的退避上限。 */
        private Duration reconnectMax = Duration.ofSeconds(60);
        /** 一轮发送失败后重试的退避起点（每轮翻倍）。 */
        private Duration retryInitial = Duration.ofSeconds(10);
        /** 重试退避的上限。 */
        private Duration retryMax = Duration.ofMinutes(10);
        /** 转发在事件总线上的分区数。 */
        private int busPartitions = 2;
        /** 事件总线上每个分区的队列容量。 */
        private int busCapacity = 16_384;
        /** 每台数采仪一次从队列里取多少条来发。 */
        private int fetchSize = 50;
        /** 已发送、已确认的记录保留多久。 */
        private Duration sentRetention = Duration.ofDays(3);
        /** 死信保留多久。 */
        private Duration deadRetention = Duration.ofDays(30);
        /** 一次按时间段补发最多进队多少条。 */
        private int replayMaxRows = 50_000;
        /** 上级提取历史数据时一次最多回多少条。 */
        private int extractMaxRows = 5_000;
        /** 上级用 1014 换钥后，上一把密钥还保留多久（解晚到的下行报文）。 */
        private Duration previousKeyGrace = Duration.ofHours(24);
        /** 积压上限检查、过期记录清理的间隔。 */
        private Duration maintenanceInterval = Duration.ofSeconds(30);
        /** 连通测试等应答的时间。 */
        private Duration testTimeout = Duration.ofSeconds(5);
        /** 一个上级平台同时在处理的请求上限（提取历史数据、取时间等），多出来的回 9011 QnRtn=2。 */
        private int maxUpstreamRequests = 8;
    }
}
