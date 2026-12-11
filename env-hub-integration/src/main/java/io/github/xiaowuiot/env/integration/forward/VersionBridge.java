package io.github.xiaowuiot.env.integration.forward;

import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.Hj212Versions;

import java.util.Set;

/**
 * 跨版本重组时要换的东西：版本号、数据标记、只有 2025 才有的字段和命令、2005 的因子编码。
 * <p>
 * 数据标记两版同字不同义（2017 表 8，2025 表 10、表 11），按含义换，不按字面照搬：
 * <table>
 *   <tr><th>2017 / 2005 → 2025</th><th>理由</th></tr>
 *   <tr><td>B（仪器与数采仪通讯异常）→ D</td><td>2025 的 B 是「闷炉」；表 10 的「故障」包括现场端内部通信故障</td></tr>
 *   <tr><td>S（手工输入的设定值）→ D</td><td>2025 删了 S；设定值不是测量值，按无效数据报，不冒充有效</td></tr>
 *   <tr><td>其他（N、F、M、D、C、T）照搬</td><td>含义相同</td></tr>
 * </table>
 * <table>
 *   <tr><th>2025 → 2017</th><th>理由</th></tr>
 *   <tr><td>Td（关键工况参数故障）→ D</td><td>2017 没有，最接近的是仪器故障</td></tr>
 *   <tr><td>St、Stc、Sth、Sd、Sr、B（生产工况）→ F</td><td>2017 只有 F（停运）表示生产设施不在正常运行；B 在 2017 是通讯异常，不能照搬</td></tr>
 *   <tr><td>其他照搬</td><td></td></tr>
 * </table>
 */
public final class VersionBridge {

    /** 2017 版没有的字段（2025 表 5 新增），转给 2017 目标时去掉 */
    private static final Set<String> ONLY_2025_FIELDS = Set.of("WcRtd", "WcMin", "WcAvg", "WcMax", "RawRtd", "RawMin",
            "RawAvg", "RawMax", "CompleteTime");
    private static final Set<String> PRODUCTION_2025 = Set.of("St", "Stc", "Sth", "Sd", "Sr", "B");

    private VersionBridge() {
    }

    /** 事件里的版本名（2005 / 2017 / 2025）→ Flag 里的版本号；不认识的按 2017。 */
    public static int code(String version) {
        if (version == null) {
            return Hj212Packet.VERSION_2017;
        }
        return switch (version) {
            case Hj212Versions.V2005 -> Hj212Packet.VERSION_2005;
            case Hj212Versions.V2025 -> Hj212Packet.VERSION_2025;
            default -> Hj212Packet.VERSION_2017;
        };
    }

    public static String name(int version) {
        return version >= Hj212Packet.VERSION_2025 ? Hj212Versions.V2025
                : version == Hj212Packet.VERSION_2017 ? Hj212Versions.V2017 : Hj212Versions.V2005;
    }

    /** 数据标记换到目标版本。 */
    public static String flag(String flag, int from, int to) {
        if (flag == null) {
            return null;
        }
        boolean from2025 = from >= Hj212Packet.VERSION_2025;
        boolean to2025 = to >= Hj212Packet.VERSION_2025;
        if (from2025 == to2025) {
            return flag;
        }
        if (to2025) {
            return switch (flag) {
                case "B", "S" -> "D";
                default -> flag;
            };
        }
        if ("Td".equals(flag)) {
            return "D";
        }
        return PRODUCTION_2025.contains(flag) ? "F" : flag;
    }

    /** 这个字段目标版本里有没有。 */
    public static boolean keepField(String field, int to) {
        return to >= Hj212Packet.VERSION_2025 || !ONLY_2025_FIELDS.contains(field);
    }

    /** 这个命令目标版本里有没有：只有 2025 才有的（2013、2052、2062、2111……）不转给 2017 目标。厂家扩展的命令照转。 */
    public static boolean cnSupported(String cn, int to) {
        return Hj212Commands.spec(cn, to) != null || Hj212Commands.spec(cn, Hj212Packet.VERSION_2025) == null;
    }

    /** 2005 的因子编码换成 2017 / 2025 的（附录 B 原编码一栏，按 ST 选水或气）；不是 2005 设备或对照表里没有的原样返回。 */
    public static String code2017(String code, int deviceVersion, String deviceSt) {
        if (deviceVersion != Hj212Packet.VERSION_2005) {
            return code;
        }
        return deviceSt == null ? Hj212Versions.toCode2017(code) : Hj212Versions.toCode2017(code, deviceSt);
    }
}
