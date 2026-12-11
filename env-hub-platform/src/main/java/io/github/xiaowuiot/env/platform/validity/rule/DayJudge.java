package io.github.xiaowuiot.env.platform.validity.rule;

import io.github.xiaowuiot.env.platform.validity.FlagRules.Status;

import java.util.Collection;

/**
 * 日数据有效性（表 G.1、表 G.2 第一行）：参与有效日均值统计的有效小时数据少于当日应获得数据数量的 75% 时，日数据无效。
 * <p>
 * 当日应获得的数量 = 这一天要判定的小时里，去掉停运 / 停排、废水流量为零的小时（8.1.1 e）、8.2.1 g））；
 * 缺数的小时算应获得。还没到判定时间、数采仪登记前和停用期间的小时不在输入里，也不算。
 * <p>
 * 取舍：原文的 75% 写在「主要污染物」一行，其他监测项目没有日数据的规定；这里对所有因子都用同一条，
 * 页面上一天的状态只是参考。2017 / 2005 版设备也按这一条算（2017 版附录 D 是资料性的，没有判定规则）。
 */
public final class DayJudge {

    /**
     * @param status        VALID / INVALID / STOPPED（整天都不用算）
     * @param validHours    有效小时（含修正过的）
     * @param expectedHours 应获得的小时
     */
    public record Result(Status status, int validHours, int expectedHours) {
    }

    private DayJudge() {
    }

    public static Result judge(Collection<Status> hours) {
        int expected = 0;
        int valid = 0;
        for (Status s : hours) {
            if (s == Status.STOPPED) {
                continue;
            }
            expected++;
            if (s.valid()) {
                valid++;
            }
        }
        if (expected == 0) {
            return new Result(Status.STOPPED, 0, 0);
        }
        // 有效 / 应获得 ≥ 75%
        return new Result(valid * 4 >= expected * 3 ? Status.VALID : Status.INVALID, valid, expected);
    }
}
