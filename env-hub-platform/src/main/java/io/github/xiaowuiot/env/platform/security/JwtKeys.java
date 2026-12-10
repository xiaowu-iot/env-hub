package io.github.xiaowuiot.env.platform.security;

import lombok.extern.slf4j.Slf4j;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * JWT 签名密钥（HS256）。优先用配置；没配置时读 {@code {dataDir}/keys/jwt.key}，文件不存在就随机生成一个写进去。
 * <p>
 * 密钥落盘而不是每次启动随机：否则重启后所有人都要重新登录，集群里各节点签出的令牌也互相不认。
 */
@Slf4j
public final class JwtKeys {

    private static final int KEY_BYTES = 32;

    private JwtKeys() {
    }

    public static SecretKey load(String configured, Path dataDir) {
        if (configured != null && !configured.isBlank()) {
            return toKey(decode(configured.trim(), "eh.platform.security.jwt-secret"));
        }
        Path file = dataDir.resolve("keys").resolve("jwt.key");
        try {
            if (!Files.exists(file)) {
                create(file);
            }
            return toKey(decode(Files.readString(file, StandardCharsets.US_ASCII).trim(), file.toString()));
        } catch (IOException e) {
            throw new UncheckedIOException("读写 JWT 密钥文件失败：" + file, e);
        }
    }

    private static void create(Path file) throws IOException {
        Files.createDirectories(file.getParent());
        byte[] key = new byte[KEY_BYTES];
        new SecureRandom().nextBytes(key);
        try {
            Files.writeString(file, Base64.getEncoder().encodeToString(key), StandardCharsets.US_ASCII,
                    StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        } catch (FileAlreadyExistsException e) {
            // 多个进程同时首次启动：用先写成功的那个
            return;
        }
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException ignored) {
            // Windows 没有 POSIX 权限
        }
        log.info("已生成 JWT 签名密钥：{}（集群部署时把这个文件复制到每个节点，或配置 eh.platform.security.jwt-secret）", file);
    }

    private static byte[] decode(String base64, String source) {
        byte[] key;
        try {
            key = Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("JWT 密钥不是合法的 Base64：" + source, e);
        }
        if (key.length < KEY_BYTES) {
            throw new IllegalStateException("JWT 密钥至少 32 字节（Base64 解码后）：" + source);
        }
        return key;
    }

    private static SecretKey toKey(byte[] bytes) {
        return new SecretKeySpec(bytes, "HmacSHA256");
    }
}
