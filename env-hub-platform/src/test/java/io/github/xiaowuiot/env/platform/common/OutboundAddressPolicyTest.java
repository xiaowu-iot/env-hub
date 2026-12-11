package io.github.xiaowuiot.env.platform.common;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class OutboundAddressPolicyTest {

    private static OutboundAddressPolicy policy(boolean allowPrivate, String... allowed) {
        OutboundAddressPolicy.Settings s = new OutboundAddressPolicy.Settings();
        s.setAllowPrivateNetworks(allowPrivate);
        s.setAllowedHosts(List.of(allowed));
        return new OutboundAddressPolicy(s);
    }

    @Test
    void internalAddressesAreBlockedByDefault() {
        OutboundAddressPolicy p = policy(false);
        for (String url : List.of("http://127.0.0.1:8086/actuator", "http://localhost/", "http://10.1.2.3/hook",
                "http://192.168.1.10/", "http://172.16.0.1/", "http://169.254.169.254/latest/meta-data/",
                "http://100.64.0.1/", "http://0.0.0.0/", "http://[::1]/", "http://[fd00::1]/", "http://[fe80::1]/",
                "http://[::ffff:127.0.0.1]/")) {
            assertThat(p.violation(url)).as(url).isPresent();
        }
    }

    @Test
    void ipv6WithEmbeddedIpv4IsJudgedByTheIpv4() {
        OutboundAddressPolicy p = policy(false);
        // NAT64（169.254.169.254、10.0.0.1）、IPv4 兼容地址、6to4
        for (String url : List.of("http://[64:ff9b::a9fe:a9fe]/", "http://[64:ff9b::10.0.0.1]/",
                "http://[64:ff9b:1::7f00:1]/", "http://[::127.0.0.1]/", "http://[::a00:1]/",
                "http://[2002:c0a8:0101::1]/", "http://[2002:7f00:0001::]/")) {
            assertThat(p.violation(url)).as(url).isPresent();
        }
        // 内嵌的是公网地址：放行
        assertThat(p.violation("http://[64:ff9b::808:808]/")).isEmpty();
        assertThat(p.violation("http://[2002:0808:0808::1]/")).isEmpty();
    }

    @Test
    void publicAddressesPass() {
        OutboundAddressPolicy p = policy(false);
        assertThat(p.violation("https://8.8.8.8/hook")).isEmpty();
        assertThat(p.violation("http://[2001:4860:4860::8888]/")).isEmpty();
    }

    @Test
    void schemeAndHostAreChecked() {
        OutboundAddressPolicy p = policy(true);
        assertThat(p.violation("file:///etc/passwd")).isPresent();
        assertThat(p.violation("gopher://1.2.3.4/")).isPresent();
        assertThat(p.violation("http:///nohost")).isPresent();
        assertThat(p.violation("not a url")).isPresent();
    }

    @Test
    void allowListAndSwitch() {
        OutboundAddressPolicy p = policy(false, "localhost", "10.0.8.0/24", "127.0.0.1");
        assertThat(p.violation("http://localhost:11434/v1")).isEmpty();
        assertThat(p.violation("http://127.0.0.1:11434/v1")).isEmpty();
        assertThat(p.violation("http://10.0.8.20/hook")).isEmpty();
        assertThat(p.violation("http://10.0.9.20/hook")).isPresent();
        assertThat(policy(true).violation("http://10.0.9.20/hook")).isEmpty();
    }

    @Test
    void everyResolvedAddressMustPass() throws Exception {
        // 一个域名同时解析到公网和内网地址（DNS 重绑定的常见手法）：只要有一个是内网就拒绝
        AtomicInteger lookups = new AtomicInteger();
        OutboundAddressPolicy p = new OutboundAddressPolicy(new OutboundAddressPolicy.Settings(), host -> {
            lookups.incrementAndGet();
            return new InetAddress[]{InetAddress.getByName("93.184.216.34"), InetAddress.getByName("10.0.0.5")};
        });
        assertThat(p.violation("https://rebind.example/hook")).hasValueSatisfying(m -> assertThat(m).contains("10.0.0.5"));
        assertThat(lookups).hasValue(1);
        OutboundAddressPolicy unresolved = new OutboundAddressPolicy(new OutboundAddressPolicy.Settings(), host -> {
            throw new java.net.UnknownHostException(host);
        });
        assertThat(unresolved.violation("https://nowhere.example/")).isPresent();
    }
}
