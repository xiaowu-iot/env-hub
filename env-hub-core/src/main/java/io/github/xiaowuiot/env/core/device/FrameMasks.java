package io.github.xiaowuiot.env.core.device;

import java.util.regex.Pattern;

/**
 * 报文里访问密码的打码。报文监视、抓包、未登记设备的最近一帧在库里和内存里保留原文（排查密码错误要看），
 * 给到接口时按权限决定：有密钥管理权限（dau:key）的给原文，其他一律打码；推送出去的一律打码。
 */
public final class FrameMasks {

    /** 打码后的访问密码，固定长度，不露原密码的位数 */
    public static final String MASKED_PW = "******";

    /** 包头的 PW 字段（不含 NewPW：新密码在接入层已经打码） */
    private static final Pattern PW = Pattern.compile("(?<![0-9A-Za-z])PW=[^;&]+");

    private FrameMasks() {
    }

    /** 报文里的访问密码打码；null 原样返回。 */
    public static String maskPassword(String frame) {
        if (frame == null || !frame.contains("PW=")) {
            return frame;
        }
        return PW.matcher(frame).replaceAll("PW=" + MASKED_PW);
    }

    /** 同 {@link #maskPassword(String)}，作用在一帧上。 */
    public static FrameMonitor.Frame maskPassword(FrameMonitor.Frame f) {
        String masked = maskPassword(f.frame());
        return masked == f.frame() ? f : new FrameMonitor.Frame(f.time(), f.direction(), masked, f.crcOk(),
                f.decrypted(), f.decryptFailed(), f.cn(), f.authenticated());
    }
}
