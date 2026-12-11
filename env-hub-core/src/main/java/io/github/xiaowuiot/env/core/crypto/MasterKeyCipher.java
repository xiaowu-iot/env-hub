package io.github.xiaowuiot.env.core.crypto;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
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
 * 库里只存密文 {@code enc:v2:Base64(IV 12 字节 + 密文 + 标签)}，加密时带附加认证数据（AAD）「表名|字段|行 ID」：
 * 密文和它所在的行绑定，有数据库写权限的人把 A 台的密文复制到 B 台，解密会失败。旧格式 {@code enc:v1:}（没有 AAD）
 * 照样能读，启动后由后台任务逐行转成 v2。业务代码统一用 {@link SecretFields}，不直接调这里，避免漏传 AAD。
 * <p>
 * 主密钥和数据库分开备份：只拿到数据库解不出密钥。接入节点和平台节点分开部署时，两边要用同一个主密钥文件。
 * <p>
 * 这个类不打印、不在异常信息里带任何明文。
 */
public final class MasterKeyCipher {

    private static final Logger log = LoggerFactory.getLogger(MasterKeyCipher.class);

    static final String PREFIX_V1 = "enc:v1:";
    static final String PREFIX_V2 = "enc:v2:";
    private static final int MASTER_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    /** 读到空文件或半截内容（另一个进程正在写）时重试几次、每次隔多久 */
    private static final int READ_ATTEMPTS = 20;
    private static final long READ_RETRY_MILLIS = 100;

    private final SecretKeySpec master;
    private final String masterFingerprint;
    private final SecureRandom random = new SecureRandom();

    public MasterKeyCipher(Path masterKeyFile) {
        byte[] key = loadOrCreateKey(masterKeyFile);
        this.master = new SecretKeySpec(key, "AES");
        this.masterFingerprint = fingerprint(key);
        log.info("主密钥指纹 {}（{}）：接入、平台分开部署时各节点的指纹应当一致", masterFingerprint,
                masterKeyFile.toAbsolutePath());
    }

    /**
     * 主密钥的指纹：SHA-256(主密钥) 前 8 位十六进制（大写）。分开部署时用来核对各节点是不是同一个主密钥文件，
     * 不能由它推出主密钥。
     */
    public String masterFingerprint() {
        return masterFingerprint;
    }

    /**
     * 加密成 {@code enc:v2:...}，带上附加认证数据（这个值所在的「表名|字段|行 ID」）；null 原样返回。
     */
    public String encrypt(String plain, String aad) {
        if (plain == null) {
            return null;
        }
        byte[] sealed = seal(plain.getBytes(StandardCharsets.UTF_8), aad(aad));
        return PREFIX_V2 + Base64.getEncoder().encodeToString(sealed);
    }

    /**
     * 解开 {@link #encrypt} 的结果（AAD 必须和加密时一样，否则失败），也能解旧格式 {@code enc:v1:}（没有 AAD）；
     * null 原样返回。
     */
    public String decrypt(String stored, String aad) {
        if (stored == null) {
            return null;
        }
        boolean v2 = stored.startsWith(PREFIX_V2);
        if (!v2 && !stored.startsWith(PREFIX_V1)) {
            throw new IllegalStateException("密文格式不对");
        }
        byte[] all;
        try {
            all = Base64.getDecoder().decode(stored.substring(PREFIX_V2.length()));
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("密文格式不对");
        }
        return new String(open(all, v2 ? aad(aad) : null), StandardCharsets.UTF_8);
    }

    /** 是不是旧格式（没有绑定行的 {@code enc:v1:}），要重新加密成 v2。 */
    public static boolean isLegacy(String stored) {
        return stored != null && stored.startsWith(PREFIX_V1);
    }

    /**
     * 按旧格式 {@code enc:v1:} 加密（没有 AAD）。只给测试造旧数据用，业务代码不要用。
     *
     * @deprecated 新数据一律用 {@link #encrypt(String, String)}
     */
    @Deprecated
    public String encryptLegacy(String plain) {
        return PREFIX_V1 + Base64.getEncoder().encodeToString(seal(plain.getBytes(StandardCharsets.UTF_8), null));
    }

    private static byte[] aad(String aad) {
        if (aad == null || aad.isEmpty()) {
            throw new IllegalArgumentException("缺少附加认证数据");
        }
        return aad.getBytes(StandardCharsets.UTF_8);
    }

    /** IV + 密文 + 标签。 */
    private byte[] seal(byte[] plain, byte[] aad) {
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, master, new GCMParameterSpec(TAG_BITS, iv));
            if (aad != null) {
                c.updateAAD(aad);
            }
            byte[] body = c.doFinal(plain);
            return ByteBuffer.allocate(IV_BYTES + body.length).put(iv).put(body).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("加密失败", e);
        }
    }

    private byte[] open(byte[] sealed, byte[] aad) {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE, master, new GCMParameterSpec(TAG_BITS, sealed, 0, IV_BYTES));
            if (aad != null) {
                c.updateAAD(aad);
            }
            return c.doFinal(sealed, IV_BYTES, sealed.length - IV_BYTES);
        } catch (GeneralSecurityException | IllegalArgumentException e) {
            // 主密钥文件被换掉、数据被篡改或者密文被挪到了别的行：不能静默返回空
            throw new IllegalStateException("解密失败（主密钥文件被换过，或者密文不属于这一行）");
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

    /**
     * 读主密钥文件，不存在时生成。多个进程（接入节点、平台节点共用一个挂载目录）可能同时首次启动：
     * <ol>
     *   <li>新密钥先写进同目录的临时文件（建文件时就是 rw-------），写完 fsync</li>
     *   <li>再用硬链接原子地放到目标名：目标已存在时链接失败，说明别的进程先放好了，用它的</li>
     *   <li>临时文件无论成败都删掉</li>
     * </ol>
     * 不用 {@code Files.move(ATOMIC_MOVE)}：它在 POSIX 上会覆盖已有的文件，两个进程就各用各的主密钥了。
     * 读到空内容或半截内容（别的进程用的是不支持硬链接的文件系统、还在写）时隔 100 毫秒重试，几次之后仍不对才报错。
     */
    public static byte[] loadOrCreateKey(Path file) {
        try {
            if (!Files.exists(file)) {
                create(file);
            }
            IllegalStateException last = null;
            for (int i = 0; i < READ_ATTEMPTS; i++) {
                try {
                    return parse(Files.readString(file, StandardCharsets.US_ASCII), file);
                } catch (IllegalStateException e) {
                    last = e;
                    sleep();
                }
            }
            throw last;
        } catch (IOException e) {
            throw new UncheckedIOException("读写主密钥文件失败：" + file, e);
        }
    }

    private static void create(Path file) throws IOException {
        Path target = file.toAbsolutePath();
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        byte[] key = new byte[MASTER_BYTES];
        new SecureRandom().nextBytes(key);
        Path tmp = target.resolveSibling(target.getFileName() + "." + Long.toHexString(new SecureRandom().nextLong())
                + ".tmp");
        try {
            writeNew(tmp, Base64.getEncoder().encodeToString(key));
            restrictToOwner(tmp);
            try {
                Files.createLink(target, tmp);
            } catch (UnsupportedOperationException e) {
                // 文件系统不支持硬链接：退回到不覆盖的改名（目标已存在时失败，但检查和改名之间不是原子的）
                Files.move(tmp, target);
            }
            log.info("已生成数采仪密钥的主密钥文件：{}（和数据库分开备份；分开部署时各节点用同一个文件）", target);
        } catch (FileAlreadyExistsException e) {
            // 别的进程先放好了：用它的
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static byte[] parse(String content, Path file) {
        try {
            byte[] key = Base64.getDecoder().decode(content.trim());
            if (key.length != MASTER_BYTES) {
                throw new IllegalStateException("主密钥文件内容不正确：" + file);
            }
            return key;
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("主密钥文件内容不正确：" + file);
        }
    }

    private static void sleep() {
        try {
            Thread.sleep(READ_RETRY_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("读主密钥文件被中断");
        }
    }

    /** 主密钥的指纹（SHA-256 前 8 位十六进制，大写）。 */
    static String fingerprint(byte[] key) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(key);
            return HexFormat.of().withUpperCase().formatHex(h, 0, 4);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * 新建文件并写入，写完 fsync。POSIX 文件系统上建文件时就带 rw-------：先按默认权限（umask 022 时是 644）建、
     * 写完再收紧的话，中间有一段别的本机用户能读到主密钥。
     */
    public static void writeNew(Path file, String content) throws IOException {
        FileAttribute<?>[] attrs = file.getFileSystem().supportedFileAttributeViews().contains("posix")
                ? new FileAttribute<?>[]{PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))}
                : new FileAttribute<?>[0];
        try (FileChannel ch = FileChannel.open(file,
                EnumSet.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE), attrs)) {
            ByteBuffer buf = ByteBuffer.wrap(content.getBytes(StandardCharsets.US_ASCII));
            while (buf.hasRemaining()) {
                ch.write(buf);
            }
            ch.force(true);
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
