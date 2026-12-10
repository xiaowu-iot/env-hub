package io.github.xiaowuiot.env.core.common;

import java.net.InetSocketAddress;
import java.net.SocketAddress;

/**
 * 远端地址统一写成 {@code host:port}（IPv6 写成 {@code [addr]:port}）。
 * {@link InetSocketAddress#toString()} 给的是 {@code /127.0.0.1:64912} 或 {@code name/127.0.0.1:64912}，
 * 接口、事件、日志、库里都不用这种写法。
 */
public final class Addresses {

    private Addresses() {
    }

    public static String format(SocketAddress address) {
        if (address == null) {
            return null;
        }
        if (address instanceof InetSocketAddress a) {
            String host = a.getAddress() != null ? a.getAddress().getHostAddress() : a.getHostString();
            return join(host, a.getPort());
        }
        return normalize(address.toString());
    }

    /**
     * 已经是字符串的地址（协议库给的 {@code String.valueOf(channel.remoteAddress())}）：去掉主机名和斜杠，IPv6 加方括号。
     * 认不出来的原样返回。
     */
    public static String normalize(String address) {
        if (address == null || address.isBlank()) {
            return address;
        }
        String s = address.trim();
        int slash = s.lastIndexOf('/');
        if (slash >= 0) {
            s = s.substring(slash + 1);
        }
        if (s.startsWith("[")) {
            return s;
        }
        int colon = s.lastIndexOf(':');
        if (colon < 0) {
            return s;
        }
        String host = s.substring(0, colon);
        String port = s.substring(colon + 1);
        if (port.isEmpty() || !port.chars().allMatch(Character::isDigit)) {
            return s;
        }
        return host.indexOf(':') >= 0 ? "[" + host + "]:" + port : s;
    }

    private static String join(String host, int port) {
        if (host == null) {
            return null;
        }
        return host.indexOf(':') >= 0 ? "[" + host + "]:" + port : host + ":" + port;
    }
}
