package io.github.xiaowuiot.env.platform.validity;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 数据完整性配置 {@code eh.validity.*}。
 */
@Data
@ConfigurationProperties(prefix = "eh.validity")
public class ValidityProperties {

    /** 一个小时过去多少分钟还没有小时数据才算缺数（现场机一般在整点后几分钟内上传上一小时的数据） */
    private int graceMinutes = 20;
    /** 后台每 10 分钟补算最近多少小时 */
    private int recalcHours = 48;
}
