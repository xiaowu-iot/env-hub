package io.github.xiaowuiot.env.platform.security;

import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.BizException;

import java.security.SecureRandom;

/**
 * 密码规则：8~64 位，至少包含字母和数字。
 */
public final class PasswordPolicy {

    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    private PasswordPolicy() {
    }

    public static void check(String password) {
        if (password == null || password.length() < 8 || password.length() > 64) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.password.length");
        }
        boolean letter = password.chars().anyMatch(Character::isLetter);
        boolean digit = password.chars().anyMatch(Character::isDigit);
        if (!letter || !digit) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.password.letterDigit");
        }
    }

    /** 随机密码（去掉了容易看错的 0/O、1/l/I），保证有字母和数字。 */
    public static String random(int length) {
        while (true) {
            StringBuilder sb = new StringBuilder(length);
            for (int i = 0; i < length; i++) {
                sb.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
            }
            String s = sb.toString();
            if (s.chars().anyMatch(Character::isDigit) && s.chars().anyMatch(Character::isLetter)) {
                return s;
            }
        }
    }
}
