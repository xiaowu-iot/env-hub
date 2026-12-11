package io.github.xiaowuiot.env.core.crypto;

/**
 * 秘密字段的加解密，所有读写 {@link SecretField} 的地方都走这里：密文绑定到所在的行（表名|字段|行 ID），
 * 不会有地方漏传、传错。
 */
public final class SecretFields {

    private final MasterKeyCipher cipher;

    public SecretFields(MasterKeyCipher cipher) {
        this.cipher = cipher;
    }

    /** 加密成要写进这一行的值（{@code enc:v2:...}）；null 原样返回。 */
    public String seal(SecretField field, long rowId, String plain) {
        return cipher.encrypt(plain, field.aad(rowId));
    }

    /** 解开这一行里存的值（v2 校验行，旧的 v1 照样能读）；null 原样返回。 */
    public String open(SecretField field, long rowId, String stored) {
        return cipher.decrypt(stored, field.aad(rowId));
    }

    /** 存的是旧格式（没有绑定行），需要重新加密。 */
    public static boolean isLegacy(String stored) {
        return MasterKeyCipher.isLegacy(stored);
    }
}
