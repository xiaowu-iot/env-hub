package io.github.xiaowuiot.env.core.crypto;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.AclEntry;
import java.nio.file.attribute.AclEntryPermission;
import java.nio.file.attribute.AclEntryType;
import java.nio.file.attribute.AclFileAttributeView;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.EnumSet;
import java.util.HexFormat;
import java.util.List;

/**
 * 数采仪秘密（通信密钥、访问密码）的加密：AES-256-GCM，主密钥放在文件里（{@code eh.hj212.key.master-key-file}，
 * 默认 {@code {eh.data-dir}/keys/master.key}），不存在时第一次用到就生成，文件权限收紧到只有当前用户可读写。
 * <p>
 * 库里只存密文 {@code enc:v1:Base64(IV 12 字节 + 密文 + 标签)}。主密钥和数据库分开备份：只拿到数据库解不出密钥。
 * 接入节点和平台节点分开部署时，两边要用同一个主密钥文件。
 * <p>
 * 这个类不打印、不在异常信息里带任何明文。
 */
public final class MasterKeyCipher {

    private static final Logger log = LoggerFactory.getLogger(MasterKeyCipher.class);

    static final String PREFIX = "enc:v1:";
    private static final int MASTER_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec master;
    private final SecureRandom random = new SecureRandom();

    public MasterKeyCipher(Path masterKeyFile) {
        this.master = new SecretKeySpec(loadOrCreate(masterKeyFile), "AES");
    }

    /** 加密成 {@code enc:v1:...}；null 原样返回。 */
    public String encrypt(String plain) {
        if (plain == null) {
            return null;
        }
        byte[] sealed = seal(plain.getBytes(StandardCharsets.UTF_8));
        return PREFIX + Base64.getEncoder().encodeToString(sealed);
    }

    /** 解开 {@link #encrypt} 的结果；null 原样返回。 */
    public String decrypt(String stored) {
        if (stored == null) {
            return null;
        }
        if (!stored.startsWith(PREFIX)) {
            throw new IllegalStateException("密文格式不对");
        }
        byte[] all;
        try {
            all = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("密文格式不对");
        }
        return new String(open(all), StandardCharsets.UTF_8);
    }

    /** 二进制版本（内存里的密钥用）：IV + 密文 + 标签。 */
    public byte[] seal(byte[] plain) {
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, master, new GCMParameterSpec(TAG_BITS, iv));
            byte[] body = c.doFinal(plain);
            return ByteBuffer.allocate(IV_BYTES + body.length).put(iv).put(body).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("加密失败", e);
        }
    }

    public byte[] open(byte[] sealed) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, master, new GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES));
            return c.doFinal(sealed, IV_BYTES, sealed.length - IV_BYTES);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            // 主密钥文件被换掉或数据被篡改：不能静默返回空
            throw new IllegalStateException("解密失败（主密钥文件被换过？）");
        }
    }

    /**
     * 密钥指纹：SHA-256(密钥) 的前 8 位十六进制（大写）。不露密钥里的任何字符——露出一部分字符的话，剩下的位数可以穷举。
     */
    public static String fingerprint(String key) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().withUpperCase().formatHex(h, 0, 4);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] loadOrCreate(Path file) {
        try {
            if (!Files.exists(file)) {
                Path parent = file.toAbsolutePath().getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                byte[] key = new byte[MASTER_BYTES];
                new SecureRandom().nextBytes(key);
                try {
                    writeNew(file, Base64.getEncoder().encodeToString(key));
                    restrictToOwner(file);
                    log.info("已生成数采仪密钥的主密钥文件：{}（和数据库分开备份；分开部署时各节点用同一个文件）",
                            file.toAbsolutePath());
                } catch (FileAlreadyExistsException e) {
                    // 多个进程同时首次启动：用先写成功的那个
                }
            }
            byte[] key = Base64.getDecoder().decode(Files.readString(file, StandardCharsets.US_ASCII).trim());
            if (key.length != MASTER_BYTES) {
                throw new IllegalStateException("主密钥文件内容不正确：" + file);
            }
            return key;
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("主密钥文件内容不正确：" + file);
        } catch (IOException e) {
            throw new UncheckedIOException("读写主密钥文件失败：" + file, e);
        }
    }

    /**
     * 新建文件并写入。POSIX 文件系统上建文件时就带 rw-------：先按默认权限（umask 022 时是 644）建、写完再收紧的话，
     * 中间有一段别的本机用户能读到主密钥。
     */
    public static void writeNew(Path file, String content) throws IOException {
        FileAttribute<?>[] attrs = file.getFileSystem().supportedFileAttributeViews().contains("posix")
                ? new FileAttribute<?>[]{PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))}
                : new FileAttribute<?>[0];
        try (SeekableByteChannel ch = Files.newByteChannel(file,
                EnumSet.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), attrs)) {
            ByteBuffer buf = ByteBuffer.wrap(content.getBytes(StandardCharsets.US_ASCII));
            while (buf.hasRemaining()) {
                ch.write(buf);
            }
        }
    }

    /** 文件只给当前用户读写：Linux 用 rw-------，Windows 把 ACL 换成只有文件属主一条。尽力而为，失败只打警告。 */
    public static void restrictToOwner(Path file) {
        try {
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-------"));
            return;
        } catch (UnsupportedOperationException ignored) {
            // 不是 POSIX 文件系统（Windows），下面用 ACL
        } catch (IOException e) {
            log.warn("收紧主密钥文件权限失败：{}", e.toString());
            return;
        }
        try {
            AclFileAttributeView view = Files.getFileAttributeView(file, AclFileAttributeView.class);
            if (view == null) {
                return;
            }
            UserPrincipal owner = Files.getOwner(file);
            AclEntry entry = AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(owner)
                    .setPermissions(EnumSet.of(AclEntryPermission.READ_DATA, AclEntryPermission.WRITE_DATA,
                            AclEntryPermission.APPEND_DATA, AclEntryPermission.READ_ATTRIBUTES,
                            AclEntryPermission.WRITE_ATTRIBUTES, AclEntryPermission.READ_NAMED_ATTRS,
                            AclEntryPermission.WRITE_NAMED_ATTRS, AclEntryPermission.READ_ACL,
                            AclEntryPermission.WRITE_ACL, AclEntryPermission.DELETE, AclEntryPermission.SYNCHRONIZE))
                    .build();
            view.setAcl(List.of(entry));
        } catch (IOException | UnsupportedOperationException | SecurityException e) {
            log.warn("收紧主密钥文件权限失败：{}", e.toString());
        }
    }
}
