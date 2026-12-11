package io.github.xiaowuiot.env.platform.common;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.ErrorCode;
import io.github.xiaowuiot.env.core.security.IpWhitelist;
import lombok.Data;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * 出站地址检查（防 SSRF）：通知 Webhook、AI 模型地址这类由后台用户填写、再由平台主动去请求的地址，
 * 默认不允许指向本机、内网、链路本地（含云主机元数据 169.254.169.254）、组播等地址，
 * 否则有渠道管理权限的人就能借平台探测、访问内网服务，还能从「测试发送」的错误信息里读到响应内容。
 * <p>
 * 主机名先解析，全部解析结果都要通过检查。检查时的解析结果会进入 JVM 的 DNS 缓存
 * （{@code networkaddress.cache.ttl}，默认 30 秒），紧接着发请求时复用同一结果，所以「检查时解析到公网、
 * 连接时解析到内网」的 DNS 重绑定窗口可以忽略——前提是别把这个缓存时间配成 0。
 * 每次发请求前都要检查，不能只在保存配置时查一次。
 */
public final class OutboundAddressPolicy {

    /** 配置项，挂在各模块自己的配置下（如 {@code eh.platform.notify.outbound}、{@code eh.ai.outbound}）。 */
    @Data
    public static class Settings {
        /** 允许访问内网、本机地址（内网部署的接收端、测试环境）。打开后只剩协议检查 */
        private boolean allowPrivateNetworks = false;
        /** 单独放行的主机名或 IP / CIDR，如 {@code localhost}、{@code 127.0.0.1}、{@code 10.0.8.0/24} */
        private List<String> allowedHosts = new ArrayList<>();
    }

    @FunctionalInterface
    public interface Resolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    private static final byte[] CGNAT = {100, 64, 0, 0};

    private final boolean allowPrivate;
    private final Set<String> hostNames = new HashSet<>();
    private final IpWhitelist networks;
    private final Resolver resolver;

    public OutboundAddressPolicy(Settings settings) {
        this(settings, InetAddress::getAllByName);
    }

    public OutboundAddressPolicy(Settings settings, Resolver resolver) {
        this.allowPrivate = settings.isAllowPrivateNetworks();
        this.resolver = resolver;
        List<String> literals = new ArrayList<>();
        for (String entry : settings.getAllowedHosts()) {
            if (entry == null || entry.isBlank()) {
                continue;
            }
            String e = entry.trim().toLowerCase(Locale.ROOT);
            if (isIpOrCidr(e)) {
                literals.add(e);
            } else {
                hostNames.add(e);
            }
        }
        this.networks = literals.isEmpty() ? null : IpWhitelist.parse(String.join(",", literals));
    }

    /** 检查不通过时抛 {@code BizException(error)}，消息说明原因。 */
    public void check(String url, ErrorCode error) {
        violation(url).ifPresent(problem -> {
            throw new BizException(error, problem);
        });
    }

    /** 不允许访问时返回原因。 */
    public Optional<String> violation(String url) {
        URI uri;
        try {
            uri = URI.create(url == null ? "" : url.trim());
        } catch (IllegalArgumentException e) {
            return Optional.of(Messages.get("platform.outbound.badUrl"));
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!scheme.equals("http") && !scheme.equals("https")) {
            return Optional.of(Messages.get("platform.outbound.httpOnly"));
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            return Optional.of(Messages.get("platform.outbound.noHost"));
        }
        String normalized = host.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        if (allowPrivate || hostNames.contains(normalized)) {
            return Optional.empty();
        }
        InetAddress[] addresses;
        try {
            addresses = resolver.resolve(normalized);
        } catch (UnknownHostException e) {
            return Optional.of(Messages.get("platform.outbound.unresolved", host));
        }
        for (InetAddress a : addresses) {
            if (internal(a) && (networks == null || !networks.allows(a.getHostAddress()))) {
                return Optional.of(Messages.get("platform.outbound.internal", host, a.getHostAddress()));
            }
        }
        return Optional.empty();
    }

    /**
     * 本机、内网、链路本地、组播、运营商级 NAT（100.64/10）、IPv6 唯一本地地址（fc00::/7）。
     * IPv6 里内嵌的 IPv4（NAT64 的 64:ff9b::/96、IPv4 兼容地址 ::a.b.c.d、6to4 的 2002::/16）
     * 按里面的 IPv4 判断，免得 {@code [64:ff9b::a9fe:a9fe]} 这类写法绕过。
     */
    static boolean internal(InetAddress a) {
        InetAddress inner = embeddedIpv4(a);
        if (inner != a) {
            return internal(inner);
        }
        if (a.isAnyLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress() || a.isSiteLocalAddress()
                || a.isMulticastAddress()) {
            return true;
        }
        byte[] b = a.getAddress();
        return switch (a) {
            case Inet4Address v4 -> b[0] == 0 || (b[0] == CGNAT[0] && (b[1] & 0xC0) == CGNAT[1]);
            // fc00::/7 唯一本地；64:ff9b:1::/48 是本地用的 NAT64 前缀，整段按内网
            case Inet6Address v6 -> (b[0] & 0xFE) == 0xFC
                    || b[0] == 0 && b[1] == 0x64 && b[2] == (byte) 0xFF && b[3] == (byte) 0x9B && b[4] == 0 && b[5] == 1;
            default -> false;
        };
    }

    /** IPv6 里内嵌的 IPv4；不是这几种格式的原样返回。 */
    static InetAddress embeddedIpv4(InetAddress a) {
        if (!(a instanceof Inet6Address)) {
            return a;
        }
        byte[] b = a.getAddress();
        boolean nat64 = b[0] == 0 && b[1] == 0x64 && b[2] == (byte) 0xFF && b[3] == (byte) 0x9B
                && zero(b, 4, 12);
        boolean compatible = zero(b, 0, 12) && ((b[12] | b[13] | b[14]) != 0 || (b[15] & 0xFF) > 1);
        try {
            if (nat64 || compatible) {
                return InetAddress.getByAddress(java.util.Arrays.copyOfRange(b, 12, 16));
            }
            if (b[0] == 0x20 && b[1] == 0x02) {
                return InetAddress.getByAddress(java.util.Arrays.copyOfRange(b, 2, 6));
            }
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
        return a;
    }

    private static boolean zero(byte[] b, int from, int to) {
        for (int i = from; i < to; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean isIpOrCidr(String entry) {
        try {
            IpWhitelist.parse(entry);
            return true;
        } catch (BizException e) {
            return false;
        }
    }
}
