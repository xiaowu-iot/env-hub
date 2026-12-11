package io.github.xiaowuiot.env.integration.support;

import lombok.extern.slf4j.Slf4j;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Objects;

/**
 * 早期版本推送目标秘密字段的加密：AES-256-GCM，密钥文件 {@code integration.key}。
 * <p>
 * 现在推送目标、转发绑定的秘密都用主密钥（{@code eh.hj212.key.master-key-file}）加密成 {@code enc:v2:}，
 * 这里只剩读旧数据：用 {@link #legacyReader(List)} 找已有的密钥文件，找不到也不再生成新的。
 * 密文格式 {@code enc:v1:Base64(IV 12 字节 + 密文 + 标签)}。
 */
@Slf4j
public final class AesGcmSecretCipher implements SecretCipher {

    static final String PREFIX = "enc:v1:";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    /** 读密钥文件，不存在时生成。 */
    public AesGcmSecretCipher(Path keyFile) {
        this.key = new SecretKeySpec(loadOrCreate(keyFile), "AES");
    }

    /**
     * 只读旧数据用：按顺序找第一个存在的密钥文件；都不存在时返回的实现遇到旧密文直接报错（说明要把文件放在哪），
     * 不会生成新的密钥文件。
     */
    public static SecretCipher legacyReader(List<Path> candidates) {
        for (Path p : candidates) {
            if (p != null && Files.isRegularFile(p)) {
                log.info("找到早期版本的互联密钥文件 {}，只用来读旧的推送配置，启动后转成主密钥加密",
                        p.toAbsolutePath());
                return new AesGcmSecretCipher(p);
            }
        }
        return new Missing(candidates.stream().filter(Objects::nonNull).toList());
    }

    @Override
    public String encrypt(String plain) {
        if (plain == null || plain.isEmpty() || plain.startsWith(PREFIX)) {
            return plain;
        }
        try {
            byte[] iv = new byte[IV_LENGTH];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            return PREFIX + Base64.getEncoder().encodeToString(
                    ByteBuffer.allocate(iv.length + encrypted.length).put(iv).put(encrypted).array());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("加密失败", e);
        }
    }

    @Override
    public String decrypt(String stored) {
        if (stored == null || !stored.startsWith(PREFIX)) {
            return stored;
        }
        try {
            byte[] all = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, all, 0, IV_LENGTH));
            return new String(cipher.doFinal(all, IV_LENGTH, all.length - IV_LENGTH), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            // 密钥文件被换掉或数据被篡改：不能静默返回空，否则会用空口令去连对端
            throw new IllegalStateException("解密失败，请检查密钥文件是否被替换", e);
        }
    }

    /** 没有旧密钥文件：没加密的值原样返回，遇到旧密文报错。 */
    private record Missing(List<Path> candidates) implements SecretCipher {

        @Override
        public String encrypt(String plain) {
            throw new UnsupportedOperationException("旧格式只读，新数据用主密钥加密");
        }

        @Override
        public String decrypt(String stored) {
            if (stored == null || !stored.startsWith(PREFIX)) {
                return stored;
            }
            throw new IllegalStateException("早期版本的推送配置要用原来的 integration.key 才能解开：把它放到 "
                    + candidates + " 之一后重启，或者在页面上重新填写这个推送目标的密码、密钥");
        }
    }

    private static byte[] loadOrCreate(Path file) {
        try {
            if (Files.isRegularFile(file)) {
                byte[] key = Base64.getDecoder().decode(Files.readString(file).trim());
                if (key.length != 32) {
                    throw new IllegalStateException("密钥文件长度不对：" + file);
                }
                return key;
            }
            Files.createDirectories(file.getParent());
            byte[] key = new byte[32];
            new SecureRandom().nextBytes(key);
            Files.writeString(file, Base64.getEncoder().encodeToString(key), StandardOpenOption.CREATE_NEW);
            try {
                Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            } catch (UnsupportedOperationException ignored) {
                // Windows 没有 POSIX 权限，靠目录权限控制
            }
            log.info("已生成平台互联密钥文件 {}，请和数据库分开备份", file.toAbsolutePath());
            return key;
        } catch (IOException e) {
            throw new UncheckedIOException("读取或生成密钥文件失败：" + file, e);
        }
    }
}
