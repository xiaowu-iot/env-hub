package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.protocol.hj212.Hj212Commands;

import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 转发用到的几个枚举放在一起：转发方式、连接方式、数据类型、队列状态。
 */
public final class ForwardTypes {

    private ForwardTypes() {
    }

    /** 转发方式。 */
    public enum Mode {
        /** 原样透传：设备发来的帧原样发给上级（同一 MN、密码、密钥） */
        RAW,
        /** 重组：换上级的 MN、密码、ST，按目标版本重新组包，需要时用上级密钥加密 */
        REBUILD
    }

    /** 到上级平台的连接方式。 */
    public enum LinkMode {
        /** 每台数采仪一条连接，和真实数采仪直连上级一样（多数上级平台一条连接只认一个 MN） */
        PER_DEVICE,
        /** 所有数采仪共用一条连接（上级平台允许一条连接上报多个 MN 时用，连接数少） */
        SHARED
    }

    /** 转发的数据类型。 */
    public enum DataType {
        /** 实时数据 2011 */
        RTD,
        /** 分钟数据 2051 */
        MINUTE,
        /** 小时数据 2061 */
        HOUR,
        /** 日数据 2031 */
        DAY,
        /** 其他：2013、2021、2041、2081 等其他 2xxx，现场机信息 3020、设备唯一标识 3019 */
        OTHER;

        /** 按 CN 归类；不转发的命令（应答、心跳、密钥、参数）返回 null。 */
        public static DataType ofCn(String cn) {
            if (cn == null) {
                return null;
            }
            return switch (cn) {
                case Hj212Commands.REALTIME -> RTD;
                case Hj212Commands.MINUTE -> MINUTE;
                case Hj212Commands.HOUR -> HOUR;
                case Hj212Commands.DAY -> DAY;
                case Hj212Commands.GET_INFO, Hj212Commands.GET_SN, Hj212Commands.OVER_LIMIT_SAMPLE -> OTHER;
                default -> cn.length() == 4 && cn.charAt(0) == '2' ? OTHER : null;
            };
        }

        /** 统计数据的 CN（上级提取历史数据、补发时用）；实时和其他数据返回 null。 */
        public String statCn() {
            return switch (this) {
                case MINUTE -> Hj212Commands.MINUTE;
                case HOUR -> Hj212Commands.HOUR;
                case DAY -> Hj212Commands.DAY;
                default -> null;
            };
        }

        /**
         * 一次读多长时间段的数据（上级提取历史数据、按时间段补发）：实时、分钟、其他 31 天，小时 1 年，日 5 年，
         * 和开放接口一致。超出的请求直接拒绝，不去扫大段的分表。
         */
        public java.time.Duration maxSpan() {
            return switch (this) {
                case HOUR -> java.time.Duration.ofDays(366);
                case DAY -> java.time.Duration.ofDays(5 * 366);
                default -> java.time.Duration.ofDays(31);
            };
        }

        /** 逗号分隔的存库形式 → 集合，不认识的忽略。 */
        public static Set<DataType> parse(String csv) {
            Set<DataType> out = EnumSet.noneOf(DataType.class);
            if (csv == null || csv.isBlank()) {
                return out;
            }
            for (String s : csv.split(",")) {
                String t = s.trim().toUpperCase(Locale.ROOT);
                for (DataType d : values()) {
                    if (d.name().equals(t)) {
                        out.add(d);
                    }
                }
            }
            return out;
        }

        public static String join(Set<DataType> types) {
            if (types == null || types.isEmpty()) {
                return "";
            }
            Set<String> names = new LinkedHashSet<>();
            for (DataType d : values()) {
                if (types.contains(d)) {
                    names.add(d.name());
                }
            }
            return String.join(",", names);
        }

        public static List<String> names(Set<DataType> types) {
            return types.stream().sorted().map(Enum::name).toList();
        }
    }

    /** 转发队列里一条记录的状态。 */
    public enum Status {
        /** 积压：还没发过（断线期间进队的、补发的） */
        PENDING,
        /** 已发送：不等应答的发出去就算完成；等应答的在等 9014 */
        SENT,
        /** 已确认：收到上级的 9014 */
        ACKED,
        /** 失败：一轮发送没成功（等 9014 超时、组包失败），按退避时间重试 */
        FAILED,
        /** 死信：失败次数超过上限，不再自动重试，可以手动重发 */
        DEAD
    }

    /** 上级平台链路的状态（接口对外）。 */
    public enum TargetStatus {
        CONNECTED, CONNECTING, DOWN, DISABLED
    }
}
