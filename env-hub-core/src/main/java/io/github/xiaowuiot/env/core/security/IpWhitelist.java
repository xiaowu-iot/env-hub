package io.github.xiaowuiot.env.core.security;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * IP 白名单：单个地址或 CIDR 网段，IPv4 / IPv6 都支持。只接受字面量地址，不做 DNS 解析
 * （按主机名放行既慢又能被 DNS 劫持绕过）。
 */
public final class IpWhitelist {

    private record Net(byte[] address, int prefix) {
        boolean contains(byte[] ip) {
            if (ip.length != address.length) {
                return false;
            }
            int full = prefix / 8;
            for (int i = 0; i < full; i++) {
                if (ip[i] != address[i]) {
                    return false;
                }
            }
            int rest = prefix % 8;
            if (rest == 0) {
                return true;
            }
            int mask = 0xFF << (8 - rest) & 0xFF;
            return (ip[full] & mask) == (address[full] & mask);
        }
    }

    public static final IpWhitelist ANY = new IpWhitelist(List.of());

    private final List<Net> nets;

    private IpWhitelist(List<Net> nets) {
        this.nets = List.copyOf(nets);
    }

    /** 解析白名单文本；有一项不合法就抛异常（保存令牌时校验）。 */
    public static IpWhitelist parse(String text) {
        if (text == null || text.isBlank()) {
            return ANY;
        }
        List<Net> nets = new ArrayList<>();
        for (String entry : Arrays.stream(text.split("[,\\s]+")).filter(s -> !s.isBlank()).toList()) {
            int slash = entry.indexOf('/');
            String host = slash < 0 ? entry : entry.substring(0, slash);
            byte[] address = literal(host);
            if (address == null) {
                throw BizException.i18n(CommonError.BAD_REQUEST, "core.ip.invalid", entry);
            }
            int prefix = address.length * 8;
            if (slash >= 0) {
                try {
                    prefix = Integer.parseInt(entry.substring(slash + 1));
                } catch (NumberFormatException e) {
                    prefix = -1;
                }
                if (prefix < 0 || prefix > address.length * 8) {
                    throw BizException.i18n(CommonError.BAD_REQUEST, "core.ip.prefixInvalid", entry);
                }
            }
            nets.add(new Net(address, prefix));
        }
        return new IpWhitelist(nets);
    }

    public boolean any() {
        return nets.isEmpty();
    }

    public boolean allows(String ip) {
        if (nets.isEmpty()) {
            return true;
        }
        byte[] address = literal(ip);
        if (address == null) {
            return false;
        }
        for (Net n : nets) {
            if (n.contains(address)) {
                return true;
            }
        }
        return false;
    }

    /** 字面量 IP → 字节；不是字面量（主机名）返回空，保证 getByName 不会去查 DNS。 */
    static byte[] literal(String s) {
        if (s == null) {
            return null;
        }
        String host = s.trim();
        if (host.startsWith("[") && host.endsWith("]")) {
            host = host.substring(1, host.length() - 1);
        }
        boolean v4 = host.matches("\\d{1,3}(\\.\\d{1,3}){3}");
        boolean v6 = host.contains(":") && host.matches("[0-9a-fA-F:.%]+");
        if (!v4 && !v6) {
            return null;
        }
        try {
            byte[] address = InetAddress.getByName(host).getAddress();
            // IPv4 映射的 IPv6 地址（::ffff:1.2.3.4）按 IPv4 比较
            if (address.length == 16 && isMappedV4(address)) {
                return Arrays.copyOfRange(address, 12, 16);
            }
            return address;
        } catch (UnknownHostException e) {
            return null;
        }
    }

    private static boolean isMappedV4(byte[] a) {
        for (int i = 0; i < 10; i++) {
            if (a[i] != 0) {
                return false;
            }
        }
        return a[10] == (byte) 0xFF && a[11] == (byte) 0xFF;
    }
}
