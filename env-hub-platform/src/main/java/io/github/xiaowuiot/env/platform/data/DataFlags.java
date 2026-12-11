package io.github.xiaowuiot.env.platform.data;

import java.util.regex.Pattern;

/**
 * 数据标记（Flag）出接口前的兜底：标记是设备原样上报的字符串，标准里只有几位字母（N、F、M、S、D、C、T、B……），
 * 不合规的（超长、带空格、尖括号、等号之类）一律换成 {@link #INVALID}，不把设备送来的任意内容交给前端。
 */
public final class DataFlags {

    /** 不合规的标记显示成这个 */
    public static final String INVALID = "?";
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9]{1,3}");

    private DataFlags() {
    }

    /** 空原样返回；合规的原样返回；其余换成 {@link #INVALID}。 */
    public static String safe(String flag) {
        if (flag == null || flag.isEmpty()) {
            return flag;
        }
        return VALID.matcher(flag).matches() ? flag : INVALID;
    }
}
