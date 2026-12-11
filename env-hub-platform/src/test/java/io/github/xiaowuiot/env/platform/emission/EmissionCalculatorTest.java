package io.github.xiaowuiot.env.platform.emission;

import io.github.xiaowuiot.env.platform.validity.FlagRules.Status;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 附录 D 排放量：按公式 D.1~D.7 和附录 C 示例里自洽的数字逐个核对。
 */
class EmissionCalculatorTest {

    private static BigDecimal d(String s) {
        return new BigDecimal(s);
    }

    @Test
    void hourlyWaterVolumeFollowsD1ToD3() {
        // 表 C.21：w00000-Avg=17.5 L/s，w00000-Cou=63.0 m³，17.5 × 3600 × 10⁻³ = 63.0
        assertThat(EmissionCalculator.volumeFromAvg(d("17.5"), "L/s")).isEqualByComparingTo("63.0");
        // 有上报的小时累计值用累计值（现场机按 5 s 瞬时流量累加的 D.3）
        EmissionCalculator.Volume v = EmissionCalculator.hourVolume(d("17.5"), d("62.8"), "L/s");
        assertThat(v.m3()).isEqualByComparingTo("62.8");
        assertThat(v.method()).isEqualTo("COU");
        v = EmissionCalculator.hourVolume(d("17.5"), null, "L/s");
        assertThat(v.m3()).isEqualByComparingTo("63.0");
        assertThat(v.method()).isEqualTo("AVG");
        // 废气流量 m³/s
        assertThat(EmissionCalculator.volumeFromAvg(d("2.5"), "m³/s")).isEqualByComparingTo("9000");
        assertThat(EmissionCalculator.hourVolume(null, null, "L/s").m3()).isNull();
        assertThat(EmissionCalculator.volumeFromAvg(d("1"), "furlong")).isNull();
    }

    @Test
    void hourlyWaterEmissionFollowsD5() {
        // mh = ρh × Vh × 10⁻³：40.1 mg/L × 63.0 m³ = 2.5263 kg
        assertThat(EmissionCalculator.hourEmission(d("40.1"), "mg/L", d("63.0"), "kg")).isEqualByComparingTo("2.5263");
        // 课后练习：12.5 L/s 一小时 45.0 m³，化学需氧量 36.0 mg/L → 1.62 kg
        BigDecimal vh = EmissionCalculator.volumeFromAvg(d("12.5"), "L/s");
        assertThat(vh).isEqualByComparingTo("45.0");
        assertThat(EmissionCalculator.hourEmission(d("36.0"), "mg/L", vh, "kg")).isEqualByComparingTo("1.62");
        // 六价铬 μg/L、排放量 g（附录 B），同样是 ×10⁻³
        assertThat(EmissionCalculator.hourEmission(d("20"), "μg/L", d("63.0"), "g")).isEqualByComparingTo("1.26");
        // 废气：mg/m³ × m³ → kg 是 ×10⁻⁶；氨的排放量单位是 g
        assertThat(EmissionCalculator.hourEmission(d("35.0"), "mg/m3", d("9000"), "kg")).isEqualByComparingTo("0.315");
        assertThat(EmissionCalculator.hourEmission(d("2.0"), "mg/m³", d("9000"), "g")).isEqualByComparingTo("18");
        assertThat(EmissionCalculator.hourEmission(d("7.5"), null, d("63.0"), "kg")).isNull();
        assertThat(EmissionCalculator.supported("mg/L", "kg")).isTrue();
        assertThat(EmissionCalculator.supported("无量纲", null)).isFalse();
    }

    @Test
    void dailyValuesFollowD4D6D7() {
        // 课程例子：非连续排放，一天 4 个小时排水
        List<EmissionCalculator.HourPoint> hours = new ArrayList<>();
        hours.add(point("40.1", "63.0", Status.VALID));
        hours.add(point("32.0", "20.0", Status.VALID));
        hours.add(point("55.0", "5.0", Status.CORRECTED));
        hours.add(point("28.0", "40.0", Status.VALID));
        // 其余小时流量为零，不参与统计
        hours.add(new EmissionCalculator.HourPoint(d("0"), d("0"), d("0"), Status.STOPPED));
        EmissionCalculator.DayResult r = EmissionCalculator.day(hours, true);
        // D.7 加权日均值 4561.3 / 128.0 = 35.635156…
        assertThat(r.avg()).isEqualByComparingTo("35.635156");
        assertThat(r.method()).isEqualTo("D.7");
        // D.6 日排放量 4.5613 kg，D.4 日排水量 128.0 m³
        assertThat(r.emission()).isEqualByComparingTo("4.5613");
        assertThat(r.volume()).isEqualByComparingTo("128.0");
        assertThat(r.hours()).isEqualTo(4);
        assertThat(r.fromValidData()).isTrue();
        // 加权日均值 × 日水量 × 10⁻³ 正好等于日排放量
        assertThat(r.avg().multiply(r.volume()).movePointLeft(3).setScale(4, java.math.RoundingMode.HALF_UP))
                .isEqualByComparingTo("4.5613");
        // 算术平均是 38.775，差在第 3 小时浓度高水量小
        EmissionCalculator.DayResult mean = EmissionCalculator.day(hours, false);
        assertThat(mean.avg()).isEqualByComparingTo("38.775");
        assertThat(mean.method()).isEqualTo("MEAN");

        // 课后练习：（50.0, 10.0）（30.0, 30.0）（20.0, 60.0）→ 加权 26.0，算术 33.33，日排放量 2.6 kg
        List<EmissionCalculator.HourPoint> ex = List.of(point("50.0", "10.0", Status.VALID),
                point("30.0", "30.0", Status.VALID), point("20.0", "60.0", Status.VALID));
        EmissionCalculator.DayResult e = EmissionCalculator.day(ex, true);
        assertThat(e.avg()).isEqualByComparingTo("26");
        assertThat(e.emission()).isEqualByComparingTo("2.6");
        assertThat(EmissionCalculator.day(ex, false).avg()).isEqualByComparingTo("33.333333");
    }

    @Test
    void dailyFlowFollowsTableC22() {
        // 表 C.22：17.5 L/s 流满 24 小时，w00000-Cou = 1512.0 m³
        List<EmissionCalculator.HourPoint> hours = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            BigDecimal vh = EmissionCalculator.volumeFromAvg(d("17.5"), "L/s");
            hours.add(new EmissionCalculator.HourPoint(d("17.5"), vh, vh, Status.VALID));
        }
        EmissionCalculator.DayResult r = EmissionCalculator.day(hours, false);
        assertThat(r.emission()).isEqualByComparingTo("1512.0");
        assertThat(r.avg()).isEqualByComparingTo("17.5");
    }

    @Test
    void invalidHoursAreUsedOnlyWhenNoValidHour() {
        // 有有效小时：只用有效的（D.6 的 n 是有效测量的小时数）
        List<EmissionCalculator.HourPoint> hours = List.of(point("40.0", "60.0", Status.VALID),
                point("80.0", "60.0", Status.INVALID), new EmissionCalculator.HourPoint(null, null, null,
                        Status.MISSING));
        EmissionCalculator.DayResult r = EmissionCalculator.day(hours, true);
        assertThat(r.hours()).isEqualTo(1);
        assertThat(r.avg()).isEqualByComparingTo("40");
        // 一个有效小时都没有：全部无效数据参与计算（8.1.1 e）、8.2.1 d）），结果标明不是有效数据算的
        r = EmissionCalculator.day(List.of(point("80.0", "60.0", Status.INVALID),
                point("40.0", "20.0", Status.INVALID)), true);
        assertThat(r.fromValidData()).isFalse();
        assertThat(r.avg()).isEqualByComparingTo("70");
        assertThat(r.emission()).isEqualByComparingTo(d("4.8").add(d("0.8")));
        // 全停运：没有可算的
        assertThat(EmissionCalculator.day(List.of(point("1", "0", Status.STOPPED)), true)).isNull();
    }

    private static EmissionCalculator.HourPoint point(String conc, String vh, Status st) {
        BigDecimal c = d(conc);
        BigDecimal v = d(vh);
        return new EmissionCalculator.HourPoint(c, v, EmissionCalculator.hourEmission(c, "mg/L", v, "kg"), st);
    }
}
