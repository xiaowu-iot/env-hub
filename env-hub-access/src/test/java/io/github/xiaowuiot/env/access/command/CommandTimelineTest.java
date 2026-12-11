package io.github.xiaowuiot.env.access.command;

import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 命令时间线：写出时绑定 QN，重发记 RESENT，9011 记 QN_RTN 并标 ACCEPTED，同 QN 或归属过来的回传记 DATA（有上限），
 * 别的命令、实时上传不算；新密码打码。
 */
class CommandTimelineTest {

    static final String MN = "888888800000000000000001";

    private final List<CommandStore.Event> events = new CopyOnWriteArrayList<>();
    private final List<CommandStore.Progress> progress = new CopyOnWriteArrayList<>();
    private final CommandStore store = new CommandStore() {
        @Override
        public void sent(NewCommand command) {
        }

        @Override
        public void finished(Finished result) {
        }

        @Override
        public void progress(Progress p) {
            progress.add(p);
        }

        @Override
        public void event(Event e) {
            events.add(e);
        }
    };

    private EmbeddedChannel channel(CommandTimeline timeline) {
        EmbeddedChannel ch = new EmbeddedChannel();
        ch.pipeline().addLast("handler", new ChannelInboundHandlerAdapter() {
            @Override
            public void channelRead(ChannelHandlerContext ctx, Object msg) {
                // 协议库在这里归属回包：历史数据标 requested
                if (msg instanceof Hj212Packet p && "2061".equals(p.getCn()) && !"x".equals(p.getQn())) {
                    p.markRequested();
                }
            }
        });
        timeline.install(ch.pipeline());
        return ch;
    }

    private static Hj212Packet packet(String qn, String cn) {
        return new Hj212Packet().setQn(qn).setSt("32").setCn(cn).setPw("123456").setMn(MN).setFlag(5);
    }

    @Test
    void stepsOfOneCommand() {
        CommandTimeline timeline = new CommandTimeline(store, Clock.systemUTC());
        EmbeddedChannel ch = channel(timeline);
        timeline.track(1L, MN, "2061");
        timeline.sent(1L, Instant.now(), Map.of("BeginTime", "20240601080000"));

        // 平台写出请求两次（同一个 QN）：第二次是重发
        ch.writeOutbound(packet("20240601085857223", "2061"));
        ch.writeOutbound(packet("20240601085857223", "2061"));
        // 9011 准备执行
        ch.writeInbound(packet("20240601085857223", "9011").putParam("QnRtn", "1"));
        // 回传：新 QN、协议库标了 requested
        for (int i = 0; i < CommandTimeline.MAX_DATA_EVENTS + 5; i++) {
            ch.writeInbound(packet("2024060108590" + i, "2061").putParam("DataTime", "20240601080000")
                    .putFactor("w01018", "Avg", "1.0"));
        }
        // 实时上传（没有归属）不算
        ch.writeInbound(packet("x", "2011").putParam("DataTime", "20240601080000"));
        timeline.finish(1L, "EXE_RTN", "ExeRtn=1", Map.of("ExeRtn", "1"));

        assertThat(events.stream().map(CommandStore.Event::kind).distinct().toList())
                .containsExactly("SENT", "RESENT", "QN_RTN", "DATA", "EXE_RTN");
        assertThat(events.stream().filter(e -> "DATA".equals(e.kind())).count())
                .isEqualTo(CommandTimeline.MAX_DATA_EVENTS);
        assertThat(events).filteredOn(e -> "DATA".equals(e.kind())).first()
                .satisfies(e -> assertThat(e.summary()).isEqualTo("CN=2061 DataTime=20240601080000 factors=1"));
        assertThat(progress).first().satisfies(p -> assertThat(p.status()).isEqualTo("ACCEPTED"));
        assertThat(progress).last().satisfies(p -> assertThat(p.status()).isEqualTo("RECEIVING"));
        // 进度合并着写（每秒最多一次），不是每条回包写一次库
        assertThat(progress.size()).isLessThan(10);
        assertThat(timeline.tracking()).isZero();
    }

    /**
     * 别的连接（密码错的、冒用 MN 的）发来同 QN 的 9011 和回包：不记进时间线、不更新进度；
     * 真设备那条连接上同 QN 的 9011 重复发也只记一次
     */
    @Test
    void repliesFromOtherConnectionsAreIgnored() {
        CommandTimeline timeline = new CommandTimeline(store, Clock.systemUTC());
        EmbeddedChannel device = channel(timeline);
        EmbeddedChannel attacker = channel(timeline);
        timeline.track(1L, MN, "1011");
        timeline.sent(1L, Instant.now(), Map.of());
        device.writeOutbound(packet("20240601085857223", "1011"));
        for (int i = 0; i < 5; i++) {
            attacker.writeInbound(packet("20240601085857223", "9011").putParam("QnRtn", "1"));
            attacker.writeInbound(packet("20240601085857223", "1011").putParam("SystemTime", "20990101000000"));
        }
        assertThat(progress).isEmpty();
        assertThat(events).extracting(CommandStore.Event::kind).containsExactly("SENT");
        assertThat(timeline.owner(packet("20240601085857223", "1011"))).isEqualTo(1L);
        for (int i = 0; i < 3; i++) {
            device.writeInbound(packet("20240601085857223", "9011").putParam("QnRtn", "1"));
        }
        assertThat(events).extracting(CommandStore.Event::kind).containsExactly("SENT", "QN_RTN");
        assertThat(progress).singleElement().satisfies(p -> assertThat(p.status()).isEqualTo("ACCEPTED"));
    }

    /** 回传数据归哪条命令：同设备、同 CN、已收到 9011、DataTime 在请求时段内；同时有两条时取 QN 新的。 */
    @Test
    void dataOwnedByAcceptedCommandCoveringDataTime() {
        CommandTimeline timeline = new CommandTimeline(store, Clock.systemUTC());
        EmbeddedChannel ch = channel(timeline);
        timeline.track(10L, MN, "2061", Map.of("BeginTime", "20240601000000", "EndTime", "20240601050000"));
        timeline.track(11L, MN, "2061", Map.of("BeginTime", "20240601060000", "EndTime", "20240601090000"));
        Hj212Packet early = packet("20240601085857400", "2061").putParam("DataTime", "20240601030000");
        early.markRequested();
        // 还没收到 9011：不归
        ch.writeOutbound(packet("20240601085857100", "2061"));
        ch.writeOutbound(packet("20240601085857200", "2061"));
        assertThat(timeline.owner(early)).isNull();
        ch.writeInbound(packet("20240601085857100", "9011").putParam("QnRtn", "1"));
        ch.writeInbound(packet("20240601085857200", "9011").putParam("QnRtn", "1"));
        assertThat(timeline.owner(early)).isEqualTo(10L);
        Hj212Packet late = packet("20240601085857500", "2061").putParam("DataTime", "20240601070000");
        late.markRequested();
        assertThat(timeline.owner(late)).isEqualTo(11L);
        // 时段外的、主动上传（没标 requested）的、别的 CN 的不归
        Hj212Packet outside = packet("20240601085857600", "2061").putParam("DataTime", "20240601100000");
        outside.markRequested();
        assertThat(timeline.owner(outside)).isNull();
        assertThat(timeline.owner(packet("20240601085857700", "2061").putParam("DataTime", "20240601030000")))
                .isNull();
        Hj212Packet minute = packet("20240601085857800", "2051").putParam("DataTime", "20240601030000");
        minute.markRequested();
        assertThat(timeline.owner(minute)).isNull();
        // 同 QN 的回包直接归它
        assertThat(timeline.owner(packet("20240601085857100", "2061"))).isEqualTo(10L);
        // 命令结束后不再归
        timeline.finish(10L, null, null, null);
        assertThat(timeline.owner(early)).isNull();
    }

    @Test
    void rejectedRequestAndMaskedFields() {
        CommandTimeline timeline = new CommandTimeline(store, Clock.systemUTC());
        EmbeddedChannel ch = channel(timeline);
        timeline.track(2L, MN, "1011");
        ch.writeOutbound(packet("20240601085857300", "1011"));
        ch.writeInbound(packet("20240601085857300", "9011").putParam("QnRtn", "3"));
        assertThat(events).singleElement().satisfies(e -> {
            assertThat(e.kind()).isEqualTo("QN_RTN");
            assertThat(e.summary()).isEqualTo("QnRtn=3");
        });
        assertThat(progress).isEmpty();
        // 参数类回包记字段，密码类打码
        Map<String, String> fields = CommandTimeline.dataFields(packet("q", "1011").putParam("SystemTime",
                "20240601085857").putParam("NewPW", "654321"));
        assertThat(fields).containsEntry("SystemTime", "20240601085857").doesNotContainValue("654321");
    }
}
