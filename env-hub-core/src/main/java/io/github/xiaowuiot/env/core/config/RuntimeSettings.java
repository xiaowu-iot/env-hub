package io.github.xiaowuiot.env.core.config;

import java.util.Optional;

/**
 * 页面上可以改、改了立即生效的设置（SPI），由平台模块实现（存在数据库里，内存缓存）。
 * <p>
 * 其他模块（媒体等）按键读取，读不到时用自己 {@code @ConfigurationProperties} 里的值兜底——
 * 单独部署、没有平台角色的节点没有这个 Bean，照样按配置文件工作。实现必须是内存读取，调用方会频繁读。
 */
public interface RuntimeSettings {

    /** 设置项当前的值；没有改过、值为空或没有这个键时返回空。 */
    Optional<String> find(String key);
}
