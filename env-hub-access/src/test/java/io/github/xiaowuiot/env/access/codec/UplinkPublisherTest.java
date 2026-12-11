package io.github.xiaowuiot.env.access.codec;

import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 现场机信息按监测因子归组、其他数据带上非因子参数。
 */
class UplinkPublisherTest {

    @Test
    void siteInfoGroupedByPolId() {
        Hj212Packet p = new Hj212Packet().setCn("3020").putParam("DataTime", "20240601085857")
                .putParam("PolId", "w01018").putFactor("i12001", "Info", "1").putFactor("i12002", "Info", "0");
        assertThat(UplinkPublisher.infoByPolId(p)).isEqualTo(Map.of("w01018", Map.of("i12001", "1", "i12002", "0")));

        Hj212Packet noPol = new Hj212Packet().setCn("3020").putParam("DataTime", "20240601085857")
                .putFactor("i22001", "Info", "0");
        assertThat(UplinkPublisher.infoByPolId(noPol)).isEqualTo(Map.of("", Map.of("i22001", "0")));
    }

    @Test
    void otherDataKeepsNonFactorParams() {
        Hj212Packet boot = new Hj212Packet().setCn("2081").putParam("DataTime", "20240601085857")
                .putParam("RestartTime", "20240601085624");
        assertThat(UplinkPublisher.withParams(boot)).isEqualTo(Map.of("", Map.of("RestartTime", "20240601085624")));

        Hj212Packet state = new Hj212Packet().setCn("2021").putParam("DataTime", "20240601085857")
                .putFactor("SB1", "RS", "1");
        assertThat(UplinkPublisher.withParams(state)).isEqualTo(Map.of("SB1", Map.of("RS", "1")));
    }
}
