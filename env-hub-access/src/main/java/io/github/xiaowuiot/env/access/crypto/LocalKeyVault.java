package io.github.xiaowuiot.env.access.crypto;

import io.github.xiaowuiot.env.core.device.KeyVault;
import lombok.extern.slf4j.Slf4j;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 密钥保管的简版：密钥用本地主密钥（AES-256-GCM）加密后放在内存里，取用时才解开。
 * 主密钥放在数据目录（{@code keys/master.key}），第一次用时生成。密钥台账落库后换成数据库实现，加密方式不变。
 * <p>
 * 日志、异常信息里都不出现密钥明文。
 */
@Slf4j
public final class LocalKeyVault implements KeyVault {

    private static final int MASTER_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    /** 一台数采仪的密钥：都是密文。 */
    private record Entry(byte[] current, String skCreateTime, Instant createdAt, byte[] previous,
                         Instant previousUntil, String fingerprint) {
    }

    private final SecretKeySpec master;
    private final Clock clock;
    private final Duration validity;
    private final Duration grace;
    private final SecureRandom random = new SecureRandom();
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    public LocalKeyVault(Path masterKeyFile, Clock clock, Duration validity, Duration grace) {
        this.master = new SecretKeySpec(loadMaster(masterKeyFile), "AES");
        this.clock = clock;
        this.validity = validity;
        this.grace = grace;
    }

    @Override
    public List<byte[]> keys(String mn) {
        Entry e = entries.get(mn);
        if (e == null) {
            return List.of();
        }
        List<byte[]> out = new ArrayList<>(2);
        out.add(decrypt(e.current()));
        if (e.previous() != null && clock.instant().isBefore(e.previousUntil())) {
            out.add(decrypt(e.previous()));
        }
        return out;
    }

    @Override
    public void put(String mn, String key, String skCreateTime) {
        entries.put(mn, new Entry(encrypt(key), skCreateTime, clock.instant(), null, null, fingerprint(key)));
    }

    @Override
    public void rotate(String mn, String newKey, String skCreateTime) {
        Instant now = clock.instant();
        entries.compute(mn, (k, old) -> new Entry(encrypt(newKey), skCreateTime, now,
                old == null ? null : old.current(), now.plus(grace), fingerprint(newKey)));
    }

    @Override
    public void remove(String mn) {
        entries.remove(mn);
    }

    @Override
    public Optional<KeyInfo> info(String mn) {
        Entry e = entries.get(mn);
        return e == null ? Optional.empty()
                : Optional.of(new KeyInfo(e.fingerprint(), e.skCreateTime(), e.createdAt(), e.createdAt().plus(validity)));
    }

    /**
     * SHA-256(密钥) 的前 8 位十六进制（大写）。不露密钥里的任何字符：露出一半字符的话，剩下的位数可以穷举。
     */
    static String fingerprint(String key) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().withUpperCase().formatHex(h, 0, 4);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private byte[] encrypt(String key) {
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, master, new GCMParameterSpec(TAG_BITS, iv));
            byte[] body = c.doFinal(key.getBytes(StandardCharsets.US_ASCII));
            byte[] out = new byte[IV_BYTES + body.length];
            System.arraycopy(iv, 0, out, 0, IV_BYTES);
            System.arraycopy(body, 0, out, IV_BYTES, body.length);
            return out;
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("密钥加密失败", e);
        }
    }

    private byte[] decrypt(byte[] sealed) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, master, new GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES));
            return c.doFinal(sealed, IV_BYTES, sealed.length - IV_BYTES);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("密钥解密失败（主密钥文件被换过？）", e);
        }
    }

    private static byte[] loadMaster(Path file) {
        try {
            if (!Files.exists(file)) {
                Files.createDirectories(file.toAbsolutePath().getParent());
                byte[] key = new byte[MASTER_BYTES];
                new SecureRandom().nextBytes(key);
                try {
                    Files.writeString(file, Base64.getEncoder().encodeToString(key), StandardCharsets.US_ASCII,
                            StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                    try {
                        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
                    } catch (UnsupportedOperationException ignored) {
                        // Windows 没有 POSIX 权限
                    }
                    log.info("已生成数采仪密钥的主密钥：{}（备份数据时一起备份）", file);
                } catch (FileAlreadyExistsException e) {
                    // 多个进程同时首次启动：用先写成功的那个
                }
            }
            byte[] key = Base64.getDecoder().decode(Files.readString(file, StandardCharsets.US_ASCII).trim());
            if (key.length != MASTER_BYTES) {
                throw new IllegalStateException("主密钥文件内容不正确：" + file);
            }
            return key;
        } catch (IOException e) {
            throw new UncheckedIOException("读写主密钥文件失败：" + file, e);
        }
    }
}
