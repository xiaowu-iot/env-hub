package io.github.xiaowuiot.env.integration.support;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.integration.IntegrationError;
import io.github.xiaowuiot.env.integration.IntegrationProperties;

import java.io.UncheckedIOException;
import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Predicate;

/**
 * 对外连接的地址检查（防 SSRF）：推送目标、HJ 212 转发的上级平台都由管理员填地址，
 * 不加限制就能让平台去连本机管理端口、内网服务、云厂商元数据接口（169.254.169.254），
 * Webhook 的应答内容还会显示在「测试连通」和失败明细里，等于替攻击者读内网。
 * <p>
 * 规则（按顺序，先命中先生效）：
 * <ol>
 *   <li>{@code deny-cidrs} 里的地址一律拒绝；</li>
 *   <li>{@code allow-cidrs} 里的地址放行；</li>
 *   <li>通配地址（0.0.0.0、::）、组播、广播一律拒绝；</li>
 *   <li>回环、链路本地、内网（含 100.64/10 运营商 NAT、IPv6 ULA）默认拒绝，分别由
 *       {@code allow-loopback}、{@code allow-link-local}、{@code allow-private} 放行。</li>
 * </ol>
 * 检查的是<b>解析后的地址</b>，域名解析出的每个地址都要通过，避免用一个指向内网的域名绕过。
 * Netty 连接直接连检查过的那个地址（{@link #resolveAsync}），解析和连接之间不会被 DNS 重绑定换掉；
 * HTTP 客户端、MQTT、Kafka 自己解析，在每次连接前检查，依赖 JVM 的 DNS 缓存（默认 30 秒）保证两次解析一致。
 */
public final class OutboundGuard {

    private static final Cidr CGNAT = Cidr.parse("100.64.0.0/10");
    private static final Cidr NAT64 = Cidr.parse("64:ff9b::/96");
    private static final Cidr SIX_TO_FOUR = Cidr.parse("2002::/16");
    private static final Cidr UNIQUE_LOCAL = Cidr.parse("fc00::/7");

    private final boolean allowLoopback;
    private final boolean allowLinkLocal;
    private final boolean allowPrivate;
    private final List<Cidr> allow;
    private final List<Cidr> deny;
    private final Resolver resolver;

    /** 域名解析，测试里可以换成假的。 */
    @FunctionalInterface
    public interface Resolver {
        InetAddress[] resolve(String host) throws UnknownHostException;
    }

    public OutboundGuard(IntegrationProperties.Outbound policy) {
        this(policy, InetAddress::getAllByName);
    }

    public OutboundGuard(IntegrationProperties.Outbound policy, Resolver resolver) {
        this.allowLoopback = policy.isAllowLoopback();
        this.allowLinkLocal = policy.isAllowLinkLocal();
        this.allowPrivate = policy.isAllowPrivate();
        this.allow = policy.getAllowCidrs().stream().map(Cidr::parse).toList();
        this.deny = policy.getDenyCidrs().stream().map(Cidr::parse).toList();
        this.resolver = resolver;
    }

    /** 不做任何限制，只给测试用。 */
    public static OutboundGuard permitAll() {
        IntegrationProperties.Outbound p = new IntegrationProperties.Outbound();
        p.setAllowLoopback(true);
        p.setAllowLinkLocal(true);
        p.setAllowPrivate(true);
        return new OutboundGuard(p);
    }

    /**
     * 解析并检查，返回第一个地址（直接用它连接）。
     *
     * @param trusted 额外信任的地址（例如对端自己连进来的那个 IP），不受规则限制
     * @throws BizException         地址被规则拒绝（{@code INVALID_CONFIG}，配置问题，重试没有意义）
     * @throws UnknownHostException 域名解析不出来（可能是暂时的，调用方按网络错误重试）
     */
    public InetAddress resolve(String host, Predicate<InetAddress> trusted) throws UnknownHostException {
        if (host == null || host.isBlank()) {
            throw BizException.i18n(IntegrationError.INVALID_CONFIG, "outbound.empty");
        }
        String h = stripBrackets(host.trim());
        InetAddress[] addresses = resolver.resolve(h);
        if (addresses.length == 0) {
            throw new UnknownHostException(h);
        }
        for (InetAddress a : addresses) {
            if (!trusted.test(a)) {
                check(h, a);
            }
        }
        return addresses[0];
    }

    public InetAddress resolve(String host) throws UnknownHostException {
        return resolve(host, a -> false);
    }

    /**
     * 自己解析地址的客户端（HTTP、MQTT、Kafka）连接前调用：被拒绝抛 {@link BizException}，
     * 解析失败抛 {@link UncheckedIOException}（按网络错误重试）。
     */
    public void requireAllowed(String host) {
        try {
            resolve(host);
        } catch (UnknownHostException e) {
            throw new UncheckedIOException(Messages.get("outbound.unresolved", host), e);
        }
    }

    /** Kafka 的 bootstrap.servers：逗号分隔的 {@code host:port}，可能带 {@code PLAINTEXT://} 之类的前缀。 */
    public void requireAllowedServers(String servers) {
        for (String s : servers.split(",")) {
            String t = s.trim();
            if (t.isEmpty()) {
                continue;
            }
            int scheme = t.indexOf("://");
            if (scheme >= 0) {
                t = t.substring(scheme + 3);
            }
            int colon = t.lastIndexOf(':');
            String host = colon > 0 && !t.endsWith("]") ? t.substring(0, colon) : t;
            requireAllowed(host);
        }
    }

    /**
     * 在虚拟线程里解析并检查：Netty 用主机名连接时会在 IO 线程上同步做 DNS 解析，几千条链路共用的 IO 线程会被卡住。
     * 返回的 future 以 {@link BizException}（被拒绝）或 {@link UnknownHostException}（解析失败）异常结束。
     */
    public CompletableFuture<InetSocketAddress> resolveAsync(String host, int port, Predicate<InetAddress> trusted) {
        CompletableFuture<InetSocketAddress> future = new CompletableFuture<>();
        Thread.ofVirtual().name("eh-integration-dns").start(() -> {
            try {
                future.complete(new InetSocketAddress(resolve(host, trusted), port));
            } catch (Exception e) {
                future.completeExceptionally(e);
            }
        });
        return future;
    }

    public CompletableFuture<InetSocketAddress> resolveAsync(String host, int port) {
        return resolveAsync(host, port, a -> false);
    }

    /** {@link #resolveAsync} 失败原因的可读描述（日志、链路状态里显示）。 */
    public static String describe(Throwable error) {
        Throwable t = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        return t instanceof UnknownHostException ? Messages.get("outbound.unresolved", String.valueOf(t.getMessage()))
                : t.getMessage() != null ? t.getMessage() : t.toString();
    }

    /**
     * 保存配置时检查：字面量 IP 和能解析的域名当场判断，给管理员明确的提示；解析不出来的放过（可能只在生产网络里能解析），
     * 真正连接前还会再查一次。
     */
    public void validate(String host) {
        try {
            resolve(host);
        } catch (UnknownHostException e) {
            // 运行时再查
        }
    }

    /** 被拒绝的原因，允许时返回 null。 */
    String denyReason(InetAddress address) {
        InetAddress a = embeddedIpv4(address);
        if (matches(deny, a)) {
            return Messages.get("outbound.deny.range");
        }
        if (matches(allow, a)) {
            return null;
        }
        if (a.isAnyLocalAddress()) {
            return Messages.get("outbound.deny.any");
        }
        if (a.isMulticastAddress() || isBroadcast(a)) {
            return Messages.get("outbound.deny.multicast");
        }
        if (a.isLoopbackAddress()) {
            return allowLoopback ? null : Messages.get("outbound.deny.loopback");
        }
        if (a.isLinkLocalAddress()) {
            return allowLinkLocal ? null : Messages.get("outbound.deny.linkLocal");
        }
        if (isPrivate(a)) {
            return allowPrivate ? null : Messages.get("outbound.deny.private");
        }
        return null;
    }

    private void check(String host, InetAddress address) {
        String reason = denyReason(address);
        if (reason != null) {
            throw BizException.of(IntegrationError.OUTBOUND_DENIED, Messages.get("outbound.denied"), host,
                    address.getHostAddress(), reason);
        }
    }

    private static boolean isPrivate(InetAddress a) {
        return a.isSiteLocalAddress() || CGNAT.contains(a) || UNIQUE_LOCAL.contains(a);
    }

    private static boolean isBroadcast(InetAddress a) {
        byte[] b = a.getAddress();
        return a instanceof Inet4Address && (b[0] & b[1] & b[2] & b[3]) == (byte) 0xFF;
    }

    /** IPv6 里内嵌的 IPv4（兼容地址、NAT64、6to4）按 IPv4 判断，免得用 ::127.0.0.1 之类的写法绕过。 */
    static InetAddress embeddedIpv4(InetAddress address) {
        if (!(address instanceof Inet6Address v6)) {
            return address;
        }
        byte[] b = v6.getAddress();
        try {
            if (NAT64.contains(v6) || isCompatible(b)) {
                return InetAddress.getByAddress(Arrays.copyOfRange(b, 12, 16));
            }
            if (SIX_TO_FOUR.contains(v6)) {
                return InetAddress.getByAddress(Arrays.copyOfRange(b, 2, 6));
            }
        } catch (UnknownHostException e) {
            throw new IllegalStateException(e);
        }
        return address;
    }

    /** ::a.b.c.d（前 96 位全 0，且不是 :: 和 ::1 本身）。 */
    private static boolean isCompatible(byte[] b) {
        for (int i = 0; i < 12; i++) {
            if (b[i] != 0) {
                return false;
            }
        }
        int tail = (b[12] & 0xFF) | (b[13] & 0xFF) | (b[14] & 0xFF);
        return tail != 0 || (b[15] & 0xFF) > 1;
    }

    private static boolean matches(List<Cidr> list, InetAddress a) {
        for (Cidr c : list) {
            if (c.contains(a)) {
                return true;
            }
        }
        return false;
    }

    private static String stripBrackets(String host) {
        return host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
    }

    /** 地址段，IPv4 / IPv6 都支持；单个地址等同于 /32 或 /128。 */
    record Cidr(byte[] network, int prefix) {

        static Cidr parse(String text) {
            String t = text.trim();
            int slash = t.indexOf('/');
            String host = slash < 0 ? t : t.substring(0, slash);
            byte[] network;
            try {
                // 只接受字面量地址，不做 DNS 解析
                if (!host.matches("[0-9A-Fa-f:.]+")) {
                    throw new IllegalArgumentException("地址段只能写 IP：" + text);
                }
                network = InetAddress.getByName(host).getAddress();
            } catch (UnknownHostException e) {
                throw new IllegalArgumentException("地址段格式不对：" + text, e);
            }
            int bits = network.length * 8;
            int prefix = slash < 0 ? bits : Integer.parseInt(t.substring(slash + 1).trim());
            if (prefix < 0 || prefix > bits) {
                throw new IllegalArgumentException("地址段前缀长度不对：" + text);
            }
            return new Cidr(network, prefix);
        }

        boolean contains(InetAddress address) {
            byte[] a = address.getAddress();
            if (a.length != network.length) {
                return false;
            }
            int full = prefix / 8;
            for (int i = 0; i < full; i++) {
                if (a[i] != network[i]) {
                    return false;
                }
            }
            int rest = prefix % 8;
            if (rest == 0) {
                return true;
            }
            int mask = 0xFF << (8 - rest) & 0xFF;
            return (a[full] & mask) == (network[full] & mask);
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Cidr c && prefix == c.prefix && Arrays.equals(network, c.network);
        }

        @Override
        public int hashCode() {
            return 31 * Arrays.hashCode(network) + prefix;
        }

        @Override
        public String toString() {
            try {
                return InetAddress.getByAddress(network).getHostAddress() + "/" + prefix;
            } catch (UnknownHostException e) {
                return Arrays.toString(network) + "/" + prefix;
            }
        }
    }
}
