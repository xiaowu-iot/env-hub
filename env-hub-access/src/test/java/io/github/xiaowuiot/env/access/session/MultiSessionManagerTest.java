package io.github.xiaowuiot.env.access.session;

import io.github.xiaowuiot.protocol.codec.session.Session;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MultiSessionManagerTest {

    @Test
    void sameMnKeepsEveryConnection() {
        MultiSessionManager m = new MultiSessionManager();
        List<String> events = new ArrayList<>();
        m.addSessionListener(new MultiSessionManager.Listener() {
            @Override
            public void onOnline(Session session) {
                events.add("on " + session.getDeviceId());
            }

            @Override
            public void onOffline(Session session) {
                events.add("off " + session.getDeviceId());
            }
        });
        EmbeddedChannel a = new EmbeddedChannel();
        EmbeddedChannel b = new EmbeddedChannel();
        Session sa = m.register("MN1", "hj212", a);
        Session sb = m.register("MN1", "hj212", b);

        // 第二条连接上来不关第一条
        assertThat(a.isActive()).isTrue();
        assertThat(m.sessionsOf("MN1")).containsExactly(sa, sb);
        assertThat(m.size()).isEqualTo(2);
        // 同一连接重复登记沿用原会话
        assertThat(m.register("MN1", "hj212", a)).isSameAs(sa);

        m.unregister(a);
        assertThat(m.sessionsOf("MN1")).containsExactly(sb);
        assertThat(m.get("MN1")).isSameAs(sb);
        m.unregister(b);
        assertThat(m.get("MN1")).isNull();
        assertThat(events).containsExactly("on MN1", "on MN1", "off MN1", "off MN1");
    }

    @Test
    void connectionSwitchingMnLeavesOldOne() {
        MultiSessionManager m = new MultiSessionManager();
        EmbeddedChannel a = new EmbeddedChannel();
        m.register("MN1", "hj212", a);
        m.register("MN2", "hj212", a);
        assertThat(m.sessionsOf("MN1")).isEmpty();
        assertThat(m.sessionsOf("MN2")).hasSize(1);
    }
}
