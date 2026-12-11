package io.github.xiaowuiot.env.simulator;

import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 模拟器应答平台命令：1062 / 1064 改了间隔马上按新间隔上报；提取历史数据一条命令最多回 {@value SimulatedDevice#MAX_FETCH} 条，
 * 超过的回 ExeRtn=3。
 */
class SimulatedDeviceCommandTest {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final int FLAG_2025_ACK = 2 << 2 | Hj212Packet.FLAG_NEED_ACK;

    private final BlockingQueue<Hj212Packet> received = new LinkedBlockingQueue<>();
    private final AtomicLong qn = new AtomicLong(20260101000000000L);
    private EventLoopGroup group;
    private volatile Channel device;
    private Simulator sim;

    @BeforeEach
    void setUp() throws Exception {
        group = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        Channel server = new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(SocketChannel ch) {
                        device = ch;
                        Hj212Codecs.addTo(ch.pipeline(), Hj212Codecs.KeyLookup.NONE, Hj212Codecs.Role.PLATFORM,
                                Hj212Codecs.PlaintextPolicy.ACCEPT_WITH_ANOMALY);
                        ch.pipeline().addLast(new SimpleChannelInboundHandler<Hj212Packet>() {
                            @Override
                            protected void channelRead0(ChannelHandlerContext ctx, Hj212Packet p) {
                                received.add(p);
                            }
                        });
                    }
                }).bind("127.0.0.1", 0).sync().channel();
        int port = ((InetSocketAddress) server.localAddress()).getPort();
        sim = new Simulator(new SimulatorOptions().host("127.0.0.1").port(port).version(2025).encrypt(false)
                .rtdIntervalSeconds(3600).minuteIntervalSeconds(3600).heartbeatSeconds(0));
        sim.start();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while ((device == null || !sim.devices().getFirst().connected()) && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertThat(sim.devices().getFirst().connected()).isTrue();
    }

    @AfterEach
    void tearDown() {
        if (sim != null) {
            sim.close();
        }
        group.shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
    }

    @Test
    void setIntervalsTakeEffectImmediately() throws Exception {
        SimulatedDevice d = sim.devices().getFirst();
        assertThat(exeRtn(send(Hj212Commands.SET_RTD_INTERVAL, "RtdInterval", "1"), new ArrayList<>())).isEqualTo(1);
        assertThat(d.rtdIntervalSeconds()).isEqualTo(1);
        // 原来一小时一条，改成 1 秒后几秒内就能收到好几条实时数据
        int rtd = 0;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (rtd < 2 && System.nanoTime() < deadline) {
            Hj212Packet p = received.poll(500, TimeUnit.MILLISECONDS);
            if (p != null && Hj212Commands.REALTIME.equals(p.getCn())) {
                rtd++;
            }
        }
        assertThat(rtd).isGreaterThanOrEqualTo(2);
        assertThat(exeRtn(send(Hj212Commands.SET_RTD_INTERVAL, "RtdInterval", "0"), new ArrayList<>())).isEqualTo(3);
        assertThat(exeRtn(send(Hj212Commands.SET_RTD_INTERVAL, "RtdInterval", "3601"), new ArrayList<>()))
                .isEqualTo(3);
        assertThat(d.rtdIntervalSeconds()).isEqualTo(1);

        assertThat(exeRtn(send(Hj212Commands.SET_MIN_INTERVAL, "MinInterval", "5"), new ArrayList<>())).isEqualTo(1);
        assertThat(d.minuteIntervalSeconds()).isEqualTo(300);
        List<Hj212Packet> data = new ArrayList<>();
        assertThat(exeRtn(send(Hj212Commands.GET_MIN_INTERVAL, null, null), data)).isEqualTo(1);
        assertThat(data).anySatisfy(p -> assertThat(p.getParam("MinInterval")).isEqualTo("5"));
        assertThat(exeRtn(send(Hj212Commands.SET_MIN_INTERVAL, "MinInterval", "7"), new ArrayList<>())).isEqualTo(3);
        assertThat(d.minuteIntervalSeconds()).isEqualTo(300);
    }

    @Test
    void fetchAnswersUpToTheLimit() throws Exception {
        LocalDateTime begin = LocalDateTime.of(2026, 1, 1, 0, 0);
        List<Hj212Packet> data = new ArrayList<>();
        String q = send(Hj212Commands.MINUTE, "BeginTime", begin.format(TIME), "EndTime",
                begin.plusMinutes(SimulatedDevice.MAX_FETCH - 1).format(TIME));
        assertThat(exeRtn(q, data)).isEqualTo(1);
        assertThat(data.stream().filter(p -> Hj212Commands.MINUTE.equals(p.getCn()))).hasSize(SimulatedDevice.MAX_FETCH);

        data.clear();
        q = send(Hj212Commands.MINUTE, "BeginTime", begin.format(TIME), "EndTime",
                begin.plusMinutes(SimulatedDevice.MAX_FETCH).format(TIME));
        assertThat(exeRtn(q, data)).as("超过上限").isEqualTo(3);
        assertThat(data.stream().filter(p -> Hj212Commands.MINUTE.equals(p.getCn()))).isEmpty();

        // 小时、日：平台一条命令 24 条小时、31 条日数据，照常回
        data.clear();
        assertThat(exeRtn(send(Hj212Commands.DAY, "BeginTime", begin.format(TIME), "EndTime",
                begin.plusDays(30).format(TIME)), data)).isEqualTo(1);
        assertThat(data.stream().filter(p -> Hj212Commands.DAY.equals(p.getCn()))).hasSize(31);
    }

    /** 下发一条要求应答的请求，返回 QN。 */
    private String send(String cn, String... params) {
        SimulatedDevice d = sim.devices().getFirst();
        String q = Long.toString(qn.incrementAndGet());
        Hj212Packet p = new Hj212Packet().setQn(q).setSt("32").setCn(cn).setPw(d.password()).setMn(d.mn())
                .setFlag(FLAG_2025_ACK);
        for (int i = 0; params.length > 1 && i < params.length; i += 2) {
            if (params[i] != null) {
                p.putParam(params[i], params[i + 1]);
            }
        }
        device.writeAndFlush(p).syncUninterruptibly();
        return q;
    }

    /** 等这条请求的 9011 和 9012，返回 ExeRtn；中间收到的其他报文放进 {@code between}。 */
    private int exeRtn(String q, List<Hj212Packet> between) throws InterruptedException {
        boolean acked = false;
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Hj212Packet p = received.poll(500, TimeUnit.MILLISECONDS);
            if (p == null) {
                continue;
            }
            if (q.equals(p.getQn()) && Hj212Commands.REQUEST_ACK.equals(p.getCn())) {
                assertThat(p.getParam("QnRtn")).isEqualTo("1");
                acked = true;
            } else if (q.equals(p.getQn()) && Hj212Commands.EXEC_RESULT.equals(p.getCn())) {
                assertThat(acked).as("9011 先于 9012").isTrue();
                return Integer.parseInt(p.getParam("ExeRtn"));
            } else {
                between.add(p);
            }
        }
        throw new AssertionError("没有等到 QN=" + q + " 的 9012");
    }
}
