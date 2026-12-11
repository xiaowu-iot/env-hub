package io.github.xiaowuiot.env.integration.support;

/**
 * 早期推送配置里的密码、密钥（{@code enc:v1:}）的解密，现在只用来读旧数据：新数据统一用主密钥加密
 * （{@code io.github.xiaowuiot.env.core.crypto.SecretFields}）。默认实现见 {@link AesGcmSecretCipher#legacyReader}。
 * 另外放着秘密字段打码、「没改」判断这两个约定。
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
