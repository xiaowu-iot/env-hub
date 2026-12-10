package io.github.xiaowuiot.env.access;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * HJ 212 接入配置 {@code eh.hj212.*}。默认值即推荐值，部署时一般只改端口。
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

    /** 数据段长度上限（字节）。按原文超过 1024 应分包；现场设备不规范时可适当放宽。 */
    private int maxFrame = 1024;

    /** 未登记数采仪的处理：AUTO_CREATE 自动建档 / PENDING 进待审核列表 / REJECT 拒绝。系统设置里改过的以设置为准。 */
    private UnknownDevicePolicy unknownDevice = UnknownDevicePolicy.PENDING;

    /** 收到 CRC 错误的请求命令时，是否回 QnRtn=9。 */
    private boolean crcErrorReply = false;

    /** 连接多久没有收到任何报文判定断线。 */
    private Duration idleTimeout = Duration.ofMinutes(10);

    /** 每台数采仪在内存里保留最近多少帧原始报文。 */
    private int recentFrames = 200;

    /** 命令收到 9011 之后多久没有回包或执行结果算超时（每收到一包重新计时）。 */
    private Duration commandTimeout = Duration.ofSeconds(30);

    private Key key = new Key();

    /**
     * 预先登记的数采仪。台账页面做好之前，在配置里登记，或者调用接入接口登记（只在内存里，重启后以配置为准）。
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
        /** 密钥有效天数（附录 A.3：90 天）。 */
        private int validDays = 90;
        /** 到期前多少天开始提醒。 */
        private int remindDays = 7;
        /** 换钥后上一把密钥还保留多少小时，用来解晚到的数据。 */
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
