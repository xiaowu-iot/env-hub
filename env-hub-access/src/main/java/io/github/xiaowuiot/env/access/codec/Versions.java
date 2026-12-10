package io.github.xiaowuiot.env.access.codec;

import io.github.xiaowuiot.protocol.hj212.Hj212Packet;

/**
 * Flag 里的版本号和对外的版本名互转：0 → 2005，1 → 2017，2 → 2025。
 */
public final class Versions {

    private Versions() {
    }

    public static String name(int code) {
        return switch (code) {
            case Hj212Packet.VERSION_2005 -> "2005";
            case Hj212Packet.VERSION_2017 -> "2017";
            case Hj212Packet.VERSION_2025 -> "2025";
            default -> "unknown(" + code + ")";
        };
    }

    public static String name(Integer code) {
        return code == null ? null : name(code.intValue());
    }
}
