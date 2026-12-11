package io.github.xiaowuiot.env.core.crypto;

/**
 * 密钥有效期、上一把密钥过渡期的取值范围，启动时校验，超出直接启动失败。
 * <p>
 * 不设上限的话，为了"不过期"配成几万天，算出来的到期时间超出数据库时间列的范围，换钥、登记初始密钥都会写库失败；
 * 过渡期太长则旧密钥一直能用，换钥就失去了意义。
 */
public final class KeyLimits {

    public static final int MIN_VALID_DAYS = 1;
    public static final int MAX_VALID_DAYS = 3650;
    public static final int MIN_GRACE_HOURS = 1;
    public static final int MAX_GRACE_HOURS = 720;

    private KeyLimits() {
    }

    /** {@code eh.hj212.key.valid-days} 在 1~3650 之间，否则抛异常（启动失败）。 */
    public static int validDays(int days) {
        if (days < MIN_VALID_DAYS || days > MAX_VALID_DAYS) {
            throw new IllegalStateException("配置 eh.hj212.key.valid-days=" + days + " 超出范围，应在 "
                    + MIN_VALID_DAYS + "~" + MAX_VALID_DAYS + " 天之间");
        }
        return days;
    }

    /** {@code eh.hj212.key.previous-key-grace-hours} 在 1~720 之间，否则抛异常（启动失败）。 */
    public static int graceHours(int hours) {
        if (hours < MIN_GRACE_HOURS || hours > MAX_GRACE_HOURS) {
            throw new IllegalStateException("配置 eh.hj212.key.previous-key-grace-hours=" + hours + " 超出范围，应在 "
                    + MIN_GRACE_HOURS + "~" + MAX_GRACE_HOURS + " 小时之间");
        }
        return hours;
    }
}
