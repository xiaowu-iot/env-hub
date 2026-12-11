package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.protocol.codec.stats.RawMessageRecorder;
import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.codec.Hj212Codecs;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Request;
import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Server;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * 测试里的「上级平台」：协议库的 212 服务端，按 MN 校验密码、用登记的密钥解密，收到的报文都留下来；
 * 应答按标准自动回（可以关掉，测等 9014 超时）；还能像真上级一样给本平台下发请求。
 */
public final class FakeUpstream implements AutoCloseable {

    public final Map<String, String> passwords = new ConcurrentHashMap<>();
    public final Map<String, List<byte[]>> keys = new ConcurrentHashMap<>();
    public final List<Hj212Packet> received = new CopyOnWriteArrayList<>();
    public volatile boolean ack = true;
    private Hj212Server server;

    public FakeUpstream start(int port) throws InterruptedException {
        server = Hj212Server.builder().port(port)
                .passwordChecker((mn, pw) -> pw != null && pw.equals(passwords.get(mn)))
                .keys(new Hj212Codecs.KeyLookup() {
                    @Override
                    public List<byte[]> keys(String mn) {
                        return keys.getOrDefault(mn, List.of());
                    }

                    @Override
                    public Mode mode(String mn) {
                        return keys.containsKey(mn) ? Mode.REQUIRED : Mode.NONE;
                    }
                })
                .ackPolicy(p -> ack ? Hj212Commands.ackFor(p) : null)
                .listener((session, p) -> {
                    received.add(p);
                    return CompletableFuture.completedFuture(null);
                })
                .build();
        // 测试要看收到的原始字节（协议库 0.2.0 起 212 接入服务默认不记原始报文）
        server.getTcpServer().setRawRecording(true);
        server.start();
        return this;
    }

    public int port() {
        return server.getTcpServer().getPort();
    }

    /** 收到的某个 MN、某个 CN 的报文。 */
    public List<Hj212Packet> received(String mn, String cn) {
        return received.stream().filter(p -> mn.equals(p.getMn()) && cn.equals(p.getCn())).toList();
    }

    /** 这个 MN 的连接上收到的原始字节（按到达顺序拼起来）。 */
    public byte[] rawIn(String mn) {
        RawMessageRecorder rec = server.getTcpServer().getRawRecorder();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (RawMessageRecorder.Record r : rec.query(mn, 0, Long.MAX_VALUE)) {
            if ("IN".equals(r.direction)) {
                out.writeBytes(r.data);
            }
        }
        return out.toByteArray();
    }

    /** 原始字节按 ## + 4 位长度切成一帧一帧（加密的帧长度按明文算，和密文一样长）。 */
    public static List<byte[]> frames(byte[] raw) {
        List<byte[]> out = new ArrayList<>();
        int i = 0;
        while (i + 12 <= raw.length) {
            if (raw[i] != '#' || raw[i + 1] != '#') {
                i++;
                continue;
            }
            int len = Integer.parseInt(new String(raw, i + 2, 4, StandardCharsets.US_ASCII));
            int end = i + 6 + len + 6;
            if (end > raw.length) {
                break;
            }
            out.add(java.util.Arrays.copyOfRange(raw, i, end));
            i = end;
        }
        return out;
    }

    public Hj212CommandSender.Result request(Hj212Request req) throws Exception {
        return server.getCommandSender().send(req).get(20, TimeUnit.SECONDS);
    }

    public boolean online(String mn) {
        return server.getSessions().get(mn) != null;
    }

    @Override
    public void close() {
        if (server != null) {
            server.stop();
        }
    }
}
