package io.github.xiaowuiot.env.access.registry;

/**
 * MN（数据传输设备编码）格式。标准里 MN 最长 24 位（台账、待审核列表的列宽也是 24），由数字、字母组成；
 * 个别厂家会带 {@code - _ .}，也放行。超长或带别的字符的，多半是乱发的报文，不登记、不自动建档、不进待审核列表。
 */
public final class Mns {

    public static final int MAX_LENGTH = 24;

    private Mns() {
    }

    public static boolean valid(String mn) {
        if (mn == null || mn.isEmpty() || mn.length() > MAX_LENGTH) {
            return false;
        }
        for (int i = 0; i < mn.length(); i++) {
            char c = mn.charAt(i);
            boolean ok = c >= '0' && c <= '9' || c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z'
                    || c == '-' || c == '_' || c == '.';
            if (!ok) {
                return false;
            }
        }
        return true;
    }
}
