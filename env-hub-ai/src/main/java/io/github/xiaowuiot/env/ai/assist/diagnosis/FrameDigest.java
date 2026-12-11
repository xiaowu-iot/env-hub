package io.github.xiaowuiot.env.ai.assist.diagnosis;

import io.github.xiaowuiot.env.core.device.FrameMonitor;
import io.github.xiaowuiot.protocol.hj212.Hj212Anomaly;
import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.Hj212Split;
import io.github.xiaowuiot.protocol.hj212.Hj212Versions;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从最近的报文里提炼诊断要用的统计：多少帧 CRC 错、解不开、没通过密码校验（其中密码对不上的多少）、心跳和数据各多少、
 * 分包缺了哪几包、QN 和收到时间差多少……只留数字和时间，不留报文原文（报文里有访问密码）。
 * <p>
 * 访问密码对不对由调用方传进来的判断函数决定，这里拿不到台账里的密码。
 */
public final class FrameDigest {

    private static final String MASKED = "******";
    private static final Pattern PW = Pattern.compile("(?<![0-9A-Za-z])PW=([^;,&]*)");
    private static final DateTimeFormatter QN = DateTimeFormatter.ofPattern("uuuuMMddHHmmssSSS");
    /** 分包最后一包到了以后再等多久才算丢了（还在陆续到的不算） */
    static final Duration SPLIT_WAIT = Duration.ofMinutes(2);
    /** 最多列出几组没收齐的分包 */
    static final int MAX_SPLIT_GAPS = 5;

    private FrameDigest() {
    }

    /**
     * 一组没收齐的分包。
     *
     * @param received 收到的包号，从小到大
     */
    public record SplitGap(String cn, String dataTime, int pnum, List<Integer> received, Instant lastAt) {
    }

    /**
     * @param source             报文来自哪里：MONITOR 报文监视（内存里最近的）、CAPTURE 临时抓包、NONE 没有
     * @param unauthenticated    没通过密码校验的连接冒这个 MN 发来的帧（密码错、还没通过校验）
     * @param passwordMismatch   其中报文里的访问密码和台账登记的不一样的帧数
     * @param dataFrames         数据帧（2011、2051、2061、2031 等带 DataTime 的 2xxx）
     * @param clockOffsetMs      数据帧的 QN（现场机发送时刻）减平台收到时刻的中位数，正数表示现场机钟快；样本不够为空
     * @param plaintextData      2025 版的明文数据帧（要求加密的设备不该有）
     * @param anomalies          协议库解析时记下的宽进写法（类型名）
     * @param frameVersion       最近一帧判出的版本
     */
    public record Stats(String source, int total, int up, int down, int crcErrors, int decryptFailed,
                        int unauthenticated, int passwordMismatch, int heartbeats, int dataFrames, int refills,
                        Instant lastUp, Instant lastHeartbeat, Instant lastData, Instant lastUnauthenticated,
                        Long clockOffsetMs, int clockSamples, List<SplitGap> splitGaps, List<String> anomalies,
                        String frameVersion, int plaintextData) {

        public static Stats none() {
            return new Stats("NONE", 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, null, null, null, null, null, 0, List.of(),
                    List.of(), null, 0);
        }
    }

    private static final class Group {
        String cn;
        String dataTime;
        int pnum;
        final TreeSet<Integer> received = new TreeSet<>();
        Instant lastAt;
    }

    /**
     * @param frames     最近的报文，新的在前
     * @param passwordOk 报文里的访问密码对不对
     * @param zone       协议时区（QN 按它解释）
     */
    public static Stats of(String source, List<FrameMonitor.Frame> frames, Predicate<String> passwordOk, ZoneId zone,
                           Instant now) {
        if (frames.isEmpty()) {
            return new Stats(source, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, null, null, null, null, null, 0, List.of(),
                    List.of(), null, 0);
        }
        int up = 0;
        int down = 0;
        int crc = 0;
        int decryptFailed = 0;
        int unauth = 0;
        int pwBad = 0;
        int heartbeats = 0;
        int data = 0;
        int refills = 0;
        int plaintext = 0;
        Instant lastUp = null;
        Instant lastHb = null;
        Instant lastData = null;
        Instant lastUnauth = null;
        String version = null;
        List<Long> offsets = new ArrayList<>();
        TreeSet<String> anomalies = new TreeSet<>();
        Map<String, Group> groups = new LinkedHashMap<>();
        for (FrameMonitor.Frame f : frames) {
            if ("DOWN".equals(f.direction())) {
                down++;
                continue;
            }
            up++;
            lastUp = max(lastUp, f.time());
            if (!f.authenticated()) {
                unauth++;
                lastUnauth = max(lastUnauth, f.time());
                String pw = find(PW, f.frame());
                // 打了码的（******）比不了，不算密码错
                if (pw != null && !MASKED.equals(pw) && !passwordOk.test(pw)) {
                    pwBad++;
                }
                continue;
            }
            if (f.decryptFailed()) {
                decryptFailed++;
                continue;
            }
            if (!f.crcOk()) {
                crc++;
                continue;
            }
            Hj212Packet p = parse(f.frame());
            if (p == null) {
                continue;
            }
            if (version == null) {
                version = Hj212Versions.detect(p);
            }
            p.getAnomalies().stream().map(Hj212Anomaly::type).filter(t -> t != Hj212Anomaly.Type.MN_EMPTY)
                    .forEach(t -> anomalies.add(t.name()));
            String cn = p.getCn();
            if (Hj212Commands.HEARTBEAT.equals(cn)) {
                heartbeats++;
                lastHb = max(lastHb, f.time());
            }
            boolean isData = cn != null && cn.length() == 4 && cn.charAt(0) == '2' && p.getParam("DataTime") != null;
            if (isData) {
                data++;
                lastData = max(lastData, f.time());
                if (p.isRefill()) {
                    refills++;
                } else {
                    Long off = offset(p.getQn(), f.time(), zone);
                    if (off != null) {
                        offsets.add(off);
                    }
                }
                if (p.version() >= Hj212Packet.VERSION_2025 && !f.decrypted()) {
                    plaintext++;
                }
            }
            if (p.isSplit() && p.getPnum() != null && p.getPno() != null) {
                Group g = groups.computeIfAbsent(Hj212Split.groupKey(p), k -> new Group());
                g.cn = cn;
                g.dataTime = p.getParam("DataTime");
                g.pnum = p.getPnum();
                g.received.add(p.getPno());
                g.lastAt = max(g.lastAt, f.time());
            }
        }
        List<SplitGap> gaps = new ArrayList<>();
        for (Group g : groups.values()) {
            if (g.received.size() < g.pnum && g.lastAt != null && g.lastAt.plus(SPLIT_WAIT).isBefore(now)
                    && gaps.size() < MAX_SPLIT_GAPS) {
                gaps.add(new SplitGap(g.cn, g.dataTime, g.pnum, List.copyOf(g.received), g.lastAt));
            }
        }
        Long offset = null;
        if (offsets.size() >= 3) {
            offsets.sort(Long::compare);
            offset = offsets.get(offsets.size() / 2);
        }
        return new Stats(source, frames.size(), up, down, crc, decryptFailed, unauth, pwBad, heartbeats, data, refills,
                lastUp, lastHb, lastData, lastUnauth, offset, offsets.size(), List.copyOf(gaps),
                List.copyOf(anomalies), version, plaintext);
    }

    /** 报文监视里的一帧（##长度...CRC，没有包尾）→ 数据段解析；拆不开返回空。 */
    static Hj212Packet parse(String frame) {
        if (frame == null) {
            return null;
        }
        int start = frame.indexOf("##");
        int end = frame.lastIndexOf("&&");
        if (start < 0 || end < start + 6) {
            return null;
        }
        try {
            return Hj212Format.parse(frame.substring(start + 6, end + 2));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** QN（现场机发送时刻）减收到时刻，毫秒。 */
    static Long offset(String qn, Instant received, ZoneId zone) {
        if (qn == null || qn.length() != 17 || received == null) {
            return null;
        }
        try {
            Instant sent = LocalDateTime.parse(qn, QN).atZone(zone).toInstant();
            return sent.toEpochMilli() - received.toEpochMilli();
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    private static String find(Pattern p, String text) {
        if (text == null) {
            return null;
        }
        Matcher m = p.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private static Instant max(Instant a, Instant b) {
        return a == null ? b : b == null ? a : a.isAfter(b) ? a : b;
    }
}
