package io.github.xiaowuiot.env.access;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 附录 H 文件上传（HTTP）配置 {@code eh.media.*}：<b>预留，还没有实现</b>，不监听任何端口，这些配置项目前不起作用。
 * 附录 H 列在后续规划里。
 */
@Data
@ConfigurationProperties(prefix = "eh.media")
public class MediaProperties {

    /** 是否启动文件接收服务。 */
    private boolean enabled = true;

    /** 文件上传端口。 */
    private int port = 9213;

    /** 单个文件大小上限（字节）。 */
    private long maxFileBytes = 50L * 1024 * 1024;
}
