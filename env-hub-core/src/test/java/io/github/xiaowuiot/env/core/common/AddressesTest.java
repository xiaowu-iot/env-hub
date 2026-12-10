package io.github.xiaowuiot.env.core.common;

import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;

import static org.assertj.core.api.Assertions.assertThat;

class AddressesTest {

    @Test
    void formatsHostAndPort() throws Exception {
        assertThat(Addresses.format(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 64912)))
                .isEqualTo("127.0.0.1:64912");
        assertThat(Addresses.format(new InetSocketAddress(InetAddress.getByName("::1"), 9212)))
                .isEqualTo("[0:0:0:0:0:0:0:1]:9212");
        assertThat(Addresses.format(null)).isNull();
    }

    @Test
    void normalizesSocketAddressStrings() {
        assertThat(Addresses.normalize("/127.0.0.1:64912")).isEqualTo("127.0.0.1:64912");
        assertThat(Addresses.normalize("dau.example.com/10.0.0.8:5000")).isEqualTo("10.0.0.8:5000");
        assertThat(Addresses.normalize("/0:0:0:0:0:0:0:1:9212")).isEqualTo("[0:0:0:0:0:0:0:1]:9212");
        assertThat(Addresses.normalize("[::1]:9212")).isEqualTo("[::1]:9212");
        assertThat(Addresses.normalize("127.0.0.1:64912")).isEqualTo("127.0.0.1:64912");
        assertThat(Addresses.normalize("embedded")).isEqualTo("embedded");
        assertThat(Addresses.normalize(null)).isNull();
    }
}
