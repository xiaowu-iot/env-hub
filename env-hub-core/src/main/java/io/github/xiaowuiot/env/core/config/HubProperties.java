package io.github.xiaowuiot.env.core.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * 全局配置 {@code eh.*}。各模块自己的配置在 {@code eh.hj212.*}、{@code eh.platform.*} 等前缀下。
 */
@Data
@ConfigurationProperties(prefix = "eh")
public class HubProperties {

    /** 启用的角色，空表示全部（单机模式）。 */
    private List<HubRole> roles = new ArrayList<>();

    /** 节点号 0~1023，集群部署时每个进程不同，用于生成 ID。 */
    private int nodeId = 0;

    /** 数据目录：H2 数据库、本地文件、密钥。 */
    private Path dataDir = Path.of("data");

    /** 业务时区：按天统计、页面展示按它。报文里的时间按协议时区解析，见 {@link #protocolZone}。 */
    private String zone = "Asia/Shanghai";

    /** 协议时区：HJ 212 报文里的 QN、DataTime 按标准是北京时间，一般不用改。 */
    private String protocolZone = "Asia/Shanghai";

    /**
     * 平台默认语言：不在 HTTP 请求里产生的文案（通知、导出、定时报告）用它；请求里按浏览器 / 前端发来的
     * Accept-Language。目前内置 zh-CN、en。
     */
    private String locale = "zh-CN";

    private Storage storage = new Storage();

    @Data
    public static class Storage {
        /** 只支持 local（本地目录）；要用对象存储时自己提供 {@code FileStore} 的 Bean */
        private String type = "local";
        /** 本地存储目录，默认 {dataDir}/files */
        private Path localDir;
    }
}
