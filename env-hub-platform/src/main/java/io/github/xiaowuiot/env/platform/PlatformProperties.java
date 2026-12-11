package io.github.xiaowuiot.env.platform;

import io.github.xiaowuiot.env.platform.common.OutboundAddressPolicy;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * 平台模块配置 {@code eh.platform.*}。默认值即推荐值，部署时一般不用改。
 */
@Data
@ConfigurationProperties(prefix = "eh.platform")
public class PlatformProperties {

    private Security security = new Security();
    private Web web = new Web();
    private Retention retention = new Retention();
    private Notify notify = new Notify();
    private Lease lease = new Lease();

    @Data
    public static class Security {
        /** JWT 签名密钥（Base64，至少 32 字节）。不配置时首次启动随机生成，存到 {eh.data-dir}/keys/jwt.key */
        private String jwtSecret;
        private String issuer = "env-hub";
        private Duration accessTokenTtl = Duration.ofHours(2);
        private Duration refreshTokenTtl = Duration.ofDays(7);
        /** 同一账号连续输错几次后锁定 */
        private int maxFailedAttempts = 5;
        private Duration lockDuration = Duration.ofMinutes(15);
        /** 同一 IP 在锁定时长内最多失败几次（不分账号），防止撞库 */
        private int maxFailuresPerIp = 50;
        /** 用户权限缓存时间：角色改了之后最迟这么久生效（本节点立即生效） */
        private Duration authorityCacheTtl = Duration.ofMinutes(1);
        /**
         * 首次启动建 admin 时用的密码；空表示随机生成，写到 {eh.data-dir}/initial-admin-password.txt，
         * 管理员第一次改密码后自动删除这个文件
         */
        private String bootstrapAdminPassword;
        /** 管理员和新用户默认挂在哪个组织 */
        private long defaultOrgId = 1L;
    }

    @Data
    public static class Web {
        /** 允许跨域的前端地址（开发时 Vite 默认端口） */
        private List<String> corsAllowedOrigins = new ArrayList<>(List.of("http://localhost:5173"));
    }

    @Data
    public static class Retention {
        private int auditLogDays = 180;
        private int loginLogDays = 180;
    }

    @Data
    public static class Notify {
        /** 同时在发的外部通知上限 */
        private int maxConcurrent = 16;
        private int queueCapacity = 10_000;
        private Duration httpTimeout = Duration.ofSeconds(5);
        /** 失败重试次数（不含第一次）和首次退避，之后每次翻倍 */
        private int maxRetries = 2;
        private Duration retryBackoff = Duration.ofSeconds(2);
        /** 邮件发件人，空时用 spring.mail.username */
        private String mailFrom;
        private int recordRetentionDays = 90;
        /** 渠道地址的出站检查：默认不允许 Webhook 指向本机和内网（防 SSRF），内网部署的接收端加白名单 */
        private OutboundAddressPolicy.Settings outbound = new OutboundAddressPolicy.Settings();
    }

    /**
     * 多个平台节点之间的租约（报警引擎、定时任务只让一个节点跑），见 {@link io.github.xiaowuiot.env.platform.lease.Leases}。
     * 单节点部署不用改。
     */
    @Data
    public static class Lease {
        /** 关掉时不查库、每个节点都当自己持有（只在确定只有一个平台节点时关） */
        private boolean enabled = true;
        /** 一次续约管多久：持有者失联后最多这么久别的节点接管 */
        private Duration ttl = Duration.ofSeconds(30);
        /** 多久续一次 */
        private Duration renewInterval = Duration.ofSeconds(10);
        /** 本节点的标识，空时用「主机名#节点号」；同一台机器上开多个平台节点时节点号（eh.node-id）要不同 */
        private String holder;
    }
}
