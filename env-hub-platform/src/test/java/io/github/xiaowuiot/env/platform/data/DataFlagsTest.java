package io.github.xiaowuiot.env.platform.data;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 设备上报的数据标记出接口前要合规：标准里的几位字母原样，夹带 HTML 之类的换成「?」。
 */
class DataFlagsTest {

    @Test
    void standardFlagsPassOthersAreReplaced() {
        assertThat(DataFlags.safe("N")).isEqualTo("N");
        assertThat(DataFlags.safe("D")).isEqualTo("D");
        assertThat(DataFlags.safe(null)).isNull();
        assertThat(DataFlags.safe("<img src=x onerror=alert(1)>")).isEqualTo(DataFlags.INVALID);
        assertThat(DataFlags.safe("N D")).isEqualTo(DataFlags.INVALID);
        assertThat(DataFlags.safe("ABCD")).isEqualTo(DataFlags.INVALID);
    }

    @Test
    void seriesAndLatestValuesUseTheSafeFlag() {
        var p = new DataQueryService.SeriesPoint(Instant.now(), BigDecimal.ONE, null, null, "<b>", false);
        assertThat(p.flag()).isEqualTo("?");
        var f = new DataQueryService.LatestFactor("w01018", "COD", "mg/L", "1", null, "x=1", false, null, null, null,
                Instant.now(), 1L);
        assertThat(f.flag()).isEqualTo("?");
    }

    @Test
    void statFlagsAreCheckedBeforeStorage() {
        // 入库前先截到 3 位再校验：完整性判定只会拿到合规的标记或「?」
        var bad = io.github.xiaowuiot.env.platform.data.store.StatRow.parse(
                java.util.Map.of("Avg", "1.2", "Flag", "<s>", "EFlag", "A;B"));
        assertThat(bad.flag()).isEqualTo("?");
        assertThat(bad.eflag()).isEqualTo("?");
        var ok = io.github.xiaowuiot.env.platform.data.store.StatRow.parse(java.util.Map.of("Avg", "1.2", "Flag", "N"));
        assertThat(ok.flag()).isEqualTo("N");
    }
}
