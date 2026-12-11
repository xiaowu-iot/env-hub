package io.github.xiaowuiot.env.access;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * HJ 212 接入配置 {@code eh.hj212.*}。默认值即推荐值，部署时一般只改端口。
 * <p>
 * 接收上限固定：数据段最长 9999 字节（长度字段只有 4 位），超过标准 1024 字节的照收并记异常。
 * CRC 错的帧丢弃、计数，在报文监视里能看到（crcOk=false）；不回 9011——现场机发给平台的命令里没有请求类命令
 * （1001、1013、1014 是通知，回 9013），QnRtn=9 无处可回。
 */
@Data
@ConfigurationProperties(prefix = "eh.hj212")
public class AccessProperties {

    /** 是否启动 HJ 212 TCP 服务。 */
    private boolean enabled = true;

    /** 数采仪接入端口，0 表示随机端口（测试用）。 */
    private int port = 9212;

    /** 只监听某个地址，空表示所有网卡。 */
    private String bindAddress;

    /** 未登记数采仪的处理：AUTO_CREATE 自动建档 / PENDING 进待审核列表 / REJECT 拒绝。系统设置里改过的以设置为准。 */
    private UnknownDevicePolicy unknownDevice = UnknownDevicePolicy.PENDING;

    /** 连接多久没有收到任何报文判定断线。 */
    private Duration idleTimeout = Duration.ofMinutes(10);

    /** 接入端口最多同时有多少条连接，超过的新连接直接断开；0 表示不限。 */
    private int maxConnections = 20_000;

    /**
     * 同一个远端 IP 最多同时有多少条连接，0 表示不限（默认）。物联网卡走运营商专网时很多台共用一个出口 IP，
     * 设之前先看现场的出口情况。
     */
    private int maxConnectionsPerIp = 0;

    /** 同一个 MN 最多同时保留多少条连接，再上来的挤掉最久没有报文的那条；0 表示不限。 */
    private int maxConnectionsPerMn = 8;

    /**
     * 连上之后多久还没有一帧通过密码校验（也没有发联网激活请求 1001）就断开，0 表示不限。
     * 正常的数采仪连上就发数据或心跳，默认 60 秒很宽松。
     */
    private Duration authTimeout = Duration.ofSeconds(60);

    /**
     * 一条连接上最多报几个不同的硬件序号（联网激活 1001，MN 为空、不校验密码），超了断开；0 表示不限。
     * 一台没激活的数采仪一条连接只有一个硬件序号。
     */
    private int maxHardwareSnPerConnection = 2;

    /** 待激活列表最多记多少个硬件序号，满了新的不再记（已有的照常更新）；0 表示不限。 */
    private int maxPendingActivations = 10_000;

    /**
     * 一条连接上最多出现几个不同的未登记 MN（密码校验没通过、台账里没有），超了断开；0 表示不限。
     * 一台数采仪一条连接只用一个 MN。
     */
    private int maxUnknownMnPerConnection = 2;

    /** 自动建档（AUTO_CREATE）每分钟最多建几台，超了的这一帧按未登记处理；0 表示不限。 */
    private int autoCreatePerMinute = 60;

    /** 自动建档最多建到多少台（按台账里自动建档的数采仪算），满了不再自动建；0 表示不限。 */
    private int maxAutoCreated = 10_000;

    /**
     * 档案、密钥没进缓存时触发查库，所有连接合计每秒最多多少次（每条连接另有每秒 2 次的限制）；0 表示不限。
     * 重启后成千上万台同时重连也只是排队慢慢加载，查不到的这一帧先不收，现场机会重发。
     */
    private int profileLoadsPerSecond = 200;

    /**
     * 上行数据的 DataTime 最多允许比收到时间晚多少（未来时间），超了不入库、计数、记到设备状态（时钟异常）；0 表示不查。
     * 现场机时钟比服务器快几分钟很常见，默认 10 分钟。
     */
    private Duration dataTimeFutureTolerance = Duration.ofMinutes(10);

    /**
     * 上行数据的 DataTime 最早允许到多久以前，更早的同样不入库（补传、补采的历史数据都在这个范围里）；0 表示不查。默认约 5 年。
     */
    private Duration dataTimeMaxAge = Duration.ofDays(1826);

    /** 每台数采仪在内存里保留最近多少帧收发的报文（报文监视），0 表示不保留，最多 1000。 */
    private int recentFrames = 200;

    /** 报文监视全部设备合计最多占多少内存（估算），超了按最久没有报文的整台淘汰；0 表示不限。 */
    private org.springframework.util.unit.DataSize recentFramesMaxBytes = org.springframework.util.unit.DataSize.ofMegabytes(256);

    /** 报文监视里单帧最多存多少个字符（界面本来就截断显示，完整原文用临时抓包看）。 */
    private int recentFrameMaxChars = 2048;

    /** 临时抓包抓到的报文保留多久（从抓包结束算起）。 */
    private Duration rawCaptureRetention = Duration.ofHours(24);

    /** 命令收到 9011 之后多久没有回包或执行结果算超时（每收到一包重新计时），下发时没指定超时用它。 */
    private Duration commandTimeout = Duration.ofSeconds(30);

    private Key key = new Key();

    /**
     * 预先登记的数采仪：启动时库里没有这个 MN 的就登记进去（有的不动，以台账为准）；没有数据库时只在内存里。
     * 一般在台账页面登记，这里给批量部署、测试用。
     */
    private List<Device> devices = new ArrayList<>();

    public enum UnknownDevicePolicy {
        AUTO_CREATE, PENDING, REJECT
    }

    /** 加密要求：NONE 不加密 / OPTIONAL 可能加密 / REQUIRED 必须加密（2025 版默认）。 */
    public enum EncryptMode {
        NONE, OPTIONAL, REQUIRED
    }

    /** 2025 版密钥。 */
    @Data
    public static class Key {
        /** 加密保存数采仪密钥用的主密钥文件，不存在时首次启动生成；空表示 {eh.data-dir}/keys/master.key。 */
        private Path masterKeyFile;
        /** 密钥有效天数（附录 A.3：90 天），1~3650，超出启动失败。 */
        private int validDays = 90;
        /** 到期前多少天开始提醒。 */
        private int remindDays = 7;
        /** 换钥后上一把密钥还保留多少小时，用来解晚到的数据；1~720，超出启动失败。 */
        private int previousKeyGraceHours = 24;
        /** 现场机请求换钥（1014）时，平台自动生成新密钥下发。 */
        private boolean autoRotate = true;
    }

    /** 一台预先登记的数采仪。 */
    @Data
    public static class Device {
        private String mn;
        /** 访问密码 PW，空表示不校验。 */
        private String password;
        /** 加密要求，空时有密钥按 REQUIRED、没有按 NONE。 */
        private EncryptMode encrypt;
        /** 初始密钥（16 个字符），2025 版加密时填。 */
        private String key;
        private String siteName;
    }
}
