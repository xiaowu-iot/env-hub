package io.github.xiaowuiot.env.core.storage;

import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.Optional;

/**
 * 文件存储：导出文件等。内置的实现是本地目录；要用对象存储时自己实现这个接口并提供 Bean。
 * <p>
 * 键的格式由实现生成：{@code 分类/yyyyMMdd/随机名.扩展名}，只包含安全字符，调用方不要自己拼路径。
 */
public interface FileStore {

    /**
     * 保存文件。
     *
     * @param category 分类，如 {@code media}、{@code spectrum}、{@code export}
     * @param fileName 原始文件名，只用来取扩展名
     * @return 文件键
     */
    String put(String category, String fileName, InputStream content, long size) throws IOException;

    default String put(String category, String fileName, byte[] content) throws IOException {
        return put(category, fileName, new java.io.ByteArrayInputStream(content), content.length);
    }

    /** 打开文件，不存在返回空。调用方负责关闭流。 */
    Optional<InputStream> open(String key) throws IOException;

    Optional<Long> size(String key) throws IOException;

    boolean delete(String key) throws IOException;

    /**
     * 给浏览器直接下载用的临时地址。本地存储返回空（由平台接口代理下载）；对象存储返回预签名地址。
     */
    default Optional<String> presignedUrl(String key, Duration ttl) {
        return Optional.empty();
    }
}
