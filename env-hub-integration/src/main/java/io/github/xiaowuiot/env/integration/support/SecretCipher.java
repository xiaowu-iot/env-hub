package io.github.xiaowuiot.env.integration.support;

/**
 * 配置里的密码、密钥加密存库。默认实现用本地密钥文件做 AES-GCM（{@link AesGcmSecretCipher}），
 * 需要接 KMS 时提供一个自己的 Bean 即可。
 * <p>
 * 约定：空值原样返回；{@link #decrypt} 遇到没加密过的旧值（手工改库、早期数据）原样返回，不报错。
 */
public interface SecretCipher {

    /** 接口返回给前端的打码值：秘密字段「只写不读」。 */
    String MASK = "******";

    String encrypt(String plain);

    String decrypt(String stored);

    /** 前端回传的值是不是「没改」：空或打码值都视为沿用旧值。 */
    static boolean unchanged(String value) {
        return value == null || value.isEmpty() || MASK.equals(value);
    }

    static String mask(String value) {
        return value == null || value.isEmpty() ? value : MASK;
    }
}
