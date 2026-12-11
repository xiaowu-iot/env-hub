package io.github.xiaowuiot.env.ai.assist.diagnosis;

import io.github.xiaowuiot.env.core.device.FrameMonitor;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 从最近报文提炼统计：密码对不上的帧、心跳和数据、CRC 错、解不开、分包缺包、QN 和收到时间的偏差。
 */
class FrameDigestTest {

    static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    static final Instant NOW = Instant.parse("2026-12-11T02:00:00Z");
    static final DateTimeFormatter QN = DateTimeFormatter.ofPattern("yyyyMMddHHmmssSSS");
    static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    static final String MN = "010000A8900016F000169DC0";

    static String frame(String cn, Instant sent, String pw, String extraHeader, String cp) {
        String qn = QN.format(LocalDateTime.ofInstant(sent, BEIJING));
        String data = "QN=" + qn + ";ST=32;CN=" + cn + ";PW=" + pw + ";MN=" + MN + ";Flag=" + (extraHeader.isEmpty() ? 9
                : 11) + ";" + extraHeader + "CP=&&" + cp + "&&";
        return Hj212Format.frame(data).trim();
    }

    static FrameMonitor.Frame up(Instant at, String frame) {
        return new FrameMonitor.Frame(at, "UP", frame, true, false, false, null, true);
    }

    @Test
    void stats() {
        List<FrameMonitor.Frame> frames = new ArrayList<>();
        // 数据帧：现场机钟快 5 分钟
        for (int i = 0; i < 5; i++) {
            Instant at = NOW.minus(Duration.ofMinutes(10 + i));
            String dt = DT.format(LocalDateTime.ofInstant(at, BEIJING).withSecond(0));
            frames.add(up(at, frame("2011", at.plus(Duration.ofMinutes(5)), "123456", "",
                    "DataTime=" + dt + ";w01018-Rtd=25.6,w01018-Flag=N")));
        }
        // 心跳
        frames.add(up(NOW.minus(Duration.ofMinutes(1)), frame("9015", NOW.minus(Duration.ofMinutes(1)), "123456", "", "")));
        // 密码不对、没通过校验的
        frames.add(new FrameMonitor.Frame(NOW.minus(Duration.ofMinutes(2)), "UP",
                frame("2011", NOW, "999999", "", "DataTime=20261211095800;w01018-Rtd=1"), true, false, false, "2011", false));
        // CRC 错、解不开
        frames.add(new FrameMonitor.Frame(NOW.minus(Duration.ofMinutes(3)), "UP", "##0010garbage", false, false, false,
                null, true));
        frames.add(new FrameMonitor.Frame(NOW.minus(Duration.ofMinutes(3)), "UP", "##0100QN=...", false, false, true,
                "2011", true));
        // 分包：3 包只收到第 1、3 包；另一组收齐了
        Instant splitAt = NOW.minus(Duration.ofMinutes(20));
        frames.add(up(splitAt, frame("2061", splitAt, "123456", "PNUM=3;PNO=1;", "DataTime=20261211080000;w01018-Avg=1")));
        frames.add(up(splitAt, frame("2061", splitAt, "123456", "PNUM=3;PNO=3;", "DataTime=20261211080000;w21003-Avg=1")));
        frames.add(up(splitAt, frame("2061", splitAt, "123456", "PNUM=2;PNO=1;", "DataTime=20261211070000;w01018-Avg=1")));
        frames.add(up(splitAt, frame("2061", splitAt, "123456", "PNUM=2;PNO=2;", "DataTime=20261211070000;w21003-Avg=1")));
        frames.add(new FrameMonitor.Frame(NOW, "DOWN", "##0087...", true, false, false, "9014", true));

        FrameDigest.Stats s = FrameDigest.of("MONITOR", frames, "123456"::equals, BEIJING, NOW);
        assertThat(s.down()).isEqualTo(1);
        assertThat(s.unauthenticated()).isEqualTo(1);
        assertThat(s.passwordMismatch()).isEqualTo(1);
        assertThat(s.crcErrors()).isEqualTo(1);
        assertThat(s.decryptFailed()).isEqualTo(1);
        assertThat(s.heartbeats()).isEqualTo(1);
        assertThat(s.dataFrames()).isEqualTo(9);
        assertThat(s.clockOffsetMs()).isBetween(299_000L, 301_000L);
        assertThat(s.splitGaps()).hasSize(1);
        assertThat(s.splitGaps().getFirst().received()).containsExactly(1, 3);
        assertThat(s.splitGaps().getFirst().pnum()).isEqualTo(3);
        assertThat(s.frameVersion()).isEqualTo("2025");
    }

    @Test
    void splitStillArrivingIsNotLost() {
        Instant at = NOW.minus(Duration.ofSeconds(20));
        FrameDigest.Stats s = FrameDigest.of("MONITOR", List.of(up(at, frame("2061", at, "123456", "PNUM=2;PNO=1;",
                "DataTime=20261211080000;w01018-Avg=1"))), pw -> true, BEIJING, NOW);
        assertThat(s.splitGaps()).isEmpty();
    }

    @Test
    void empty() {
        FrameDigest.Stats s = FrameDigest.of("NONE", List.of(), pw -> true, BEIJING, NOW);
        assertThat(s.total()).isZero();
        assertThat(s.clockOffsetMs()).isNull();
    }
}
