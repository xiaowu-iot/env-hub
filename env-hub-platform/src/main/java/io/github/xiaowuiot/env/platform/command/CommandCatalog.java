package io.github.xiaowuiot.env.platform.command;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 命令中心的命令目录：平台能下发哪些命令、各带哪些参数、对哪个版本开放。前端只按这里返回的表单定义渲染。
 * <p>
 * 依据 HJ 212—2017 表 9、HJ 212—2025 表 12 和两版附录 C 的示例；参数取值范围按两版表 5（2017 表 4）。
 * 现场机发起的命令（1001、1013、2081、2111、3015 上传、9015）不在目录里。
 * 版本开放规则：3014、3016、3017、平台下发的 3015 只有 2017 版有；1002、1014、2013、2052、2062、3022、3024
 * 只有 2025 版有；2005 版按 2017 版的命令表处理。
 * <p>
 * 1002 赋码、1014 换钥、1072 改访问密码要同步台账，走各自的专门流程（dedicated），不能在这里直接发。
 */
public final class CommandCatalog {

    public static final String V2017 = "2017";
    public static final String V2025 = "2025";

    /** 参数的类型，前端按它选输入控件。 */
    public enum FieldType {
        NUMBER, TEXT, DATETIME, SELECT, POLID, INFOID, PASSWORD
    }

    public enum Group {
        INIT, PARAM, DATA, CONTROL
    }

    /**
     * 一个参数。
     *
     * @param key      报文里的字段名（3021 的 Info 组包时写成 {@code <InfoId>-Info}）
     * @param versions 只对哪些版本带这个参数，空表示都带（比如 3011 的 CalibrationType 只有 2025 版有）
     * @param min      NUMBER 的下限；按版本不同时用 {@link #range}
     * @param options  SELECT 的固定选项（值 → 文案键），POLID / INFOID 的选项按数采仪现取
     * @param hintKey  提示的文案键，没有为空
     */
    public record Field(String key, FieldType type, boolean required, List<String> versions,
                        Map<String, long[]> range, String pattern, Map<String, String> options, String defaultValue,
                        String hintKey) {

        /** 这个版本的取值范围 [min, max]，不限为空。 */
        public long[] range(String version) {
            if (range == null || range.isEmpty()) {
                return null;
            }
            long[] r = range.get(version);
            return r != null ? r : range.get("*");
        }

        public boolean appliesTo(String version) {
            return versions == null || versions.isEmpty() || version == null || versions.contains(version);
        }
    }

    /**
     * 一条命令。
     *
     * @param versions  对哪些版本开放，空表示都开放
     * @param dedicated 要走专门流程的命令（赋码、换钥、改密码）
     * @param noteKey   命令说明的文案键，没有为空
     */
    public record Command(String cn, Group group, List<String> versions, boolean dedicated, String noteKey,
                          List<Field> fields) {

        public boolean availableFor(String version) {
            return versions == null || versions.isEmpty() || versions.contains(version);
        }

        public Optional<Field> field(String key) {
            return fields.stream().filter(f -> f.key().equals(key)).findFirst();
        }
    }

    // ---------------- 参数 ----------------

    private static Field number(String key, boolean required, Map<String, long[]> range, String defaultValue,
                                String hintKey) {
        return new Field(key, FieldType.NUMBER, required, null, range, null, null, defaultValue, hintKey);
    }

    private static Map<String, long[]> all(long min, long max) {
        return Map.of("*", new long[]{min, max});
    }

    private static Map<String, long[]> byVersion(long min2017, long max2017, long min2025, long max2025) {
        return Map.of(V2017, new long[]{min2017, max2017}, V2025, new long[]{min2025, max2025});
    }

    /** 仪表（污染物编码），required 为 false 时表示不带就是数采仪本身（1011、1012）。 */
    private static Field polId(boolean required) {
        return new Field("PolId", FieldType.POLID, required, null, null, "[a-zA-Z0-9]{1,8}", null, null,
                required ? null : "platform.cmd.hint.polIdOptional");
    }

    private static Field time(String key, boolean required, String hintKey) {
        return new Field(key, FieldType.DATETIME, required, null, null, null, null, null, hintKey);
    }

    private static final Field BEGIN = time("BeginTime", true, null);
    private static final Field END = time("EndTime", true, null);

    private static Map<String, String> options(String prefix, String... values) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String v : values) {
            m.put(v, prefix == null ? null : prefix + v);
        }
        return m;
    }

    private static Command cmd(String cn, Group group, List<String> versions, Field... fields) {
        return new Command(cn, group, versions, false, null, List.of(fields));
    }

    private static Command cmd(String cn, Group group, List<String> versions, String noteKey, Field... fields) {
        return new Command(cn, group, versions, false, noteKey, List.of(fields));
    }

    private static final List<String> ALL = List.of();
    private static final List<String> ONLY_2017 = List.of(V2017);
    private static final List<String> ONLY_2025 = List.of(V2025);

    public static final List<Command> COMMANDS = List.of(
            // 初始化：1000 设置超时和重发（2017 表 4：0 < n ≤ 99；2025 表 5：[0, 99]）
            cmd("1000", Group.INIT, ALL,
                    number("OverTime", true, byVersion(1, 99, 0, 99), "10", "platform.cmd.hint.overTime"),
                    number("ReCount", true, byVersion(1, 99, 0, 99), "3", null)),
            new Command("1002", Group.INIT, ONLY_2025, true, "platform.cmd.note.1002", List.of()),
            // 参数
            cmd("1011", Group.PARAM, ALL, polId(false)),
            cmd("1012", Group.PARAM, ALL, polId(false), time("SystemTime", false, "platform.cmd.hint.systemTime")),
            cmd("1061", Group.PARAM, ALL),
            // 1062 实时数据间隔：2017 是 30~3600 秒，2025 是 1~3600 秒
            cmd("1062", Group.PARAM, ALL,
                    number("RtdInterval", true, byVersion(30, 3600, 1, 3600), "30", "platform.cmd.hint.rtdInterval")),
            cmd("1063", Group.PARAM, ALL),
            cmd("1064", Group.PARAM, ALL, new Field("MinInterval", FieldType.SELECT, true, null, null, null,
                    options(null, "1", "2", "3", "4", "5", "6", "10", "12", "15", "20", "30"), "10",
                    "platform.cmd.hint.minInterval")),
            new Command("1014", Group.PARAM, ONLY_2025, true, "platform.cmd.note.1014", List.of()),
            new Command("1072", Group.PARAM, ALL, true, "platform.cmd.note.1072", List.of(
                    new Field("NewPW", FieldType.PASSWORD, true, null, null, "[0-9a-zA-Z]{1,6}", null, null,
                            "platform.cmd.hint.newPw"))),
            // 数据
            cmd("2011", Group.DATA, ALL),
            cmd("2013", Group.DATA, ONLY_2025, BEGIN, END),
            cmd("2021", Group.DATA, ALL),
            cmd("2031", Group.DATA, ALL, BEGIN, END),
            cmd("2041", Group.DATA, ALL, BEGIN, END),
            cmd("2051", Group.DATA, ALL, BEGIN, END),
            cmd("2052", Group.DATA, ONLY_2025, BEGIN, END),
            cmd("2061", Group.DATA, ALL, BEGIN, END),
            cmd("2062", Group.DATA, ONLY_2025, BEGIN, END),
            // 控制：2025 版 3011 用 CalibrationType 区分零点、量程（C.41），2017 版没有这个字段
            cmd("3011", Group.CONTROL, ALL, polId(true),
                    new Field("CalibrationType", FieldType.SELECT, true, ONLY_2025, null, null,
                            options("platform.cmd.option.calibrationType.", "0", "1"), "0", null)),
            cmd("3012", Group.CONTROL, ALL, polId(true)),
            cmd("3013", Group.CONTROL, ALL, polId(true)),
            cmd("3014", Group.CONTROL, ONLY_2017, polId(true)),
            cmd("3015", Group.CONTROL, ONLY_2017),
            // 3016：2017 表 4 的字段名是 Ctime，C.35 示例写成 CTime；按字段表
            cmd("3016", Group.CONTROL, ONLY_2017, "platform.cmd.note.3016", polId(true),
                    new Field("CstartTime", FieldType.TEXT, true, null, null, "([01]\\d|2[0-3])[0-5]\\d[0-5]\\d",
                            null, "000000", "platform.cmd.hint.cstartTime"),
                    number("Ctime", true, all(1, 24), "2", "platform.cmd.hint.ctime")),
            cmd("3017", Group.CONTROL, ONLY_2017, polId(true)),
            cmd("3018", Group.CONTROL, ALL, polId(true)),
            cmd("3019", Group.CONTROL, ALL, polId(true)),
            // 3020：日志带时间段（C.47），状态、参数不带
            cmd("3020", Group.CONTROL, ALL, polId(true),
                    new Field("InfoId", FieldType.INFOID, true, null, null, "i[0-9a-z]{5}", null, null, null),
                    time("BeginTime", false, "platform.cmd.hint.infoRange"),
                    time("EndTime", false, "platform.cmd.hint.infoRange")),
            // 3021：值写成 <InfoId>-Info（C.53：InfoId=i13004;i13004-Info=168.0）
            cmd("3021", Group.CONTROL, ALL, polId(true),
                    new Field("InfoId", FieldType.INFOID, true, null, null, "i[0-9a-z]{5}", null, null, null),
                    new Field("Info", FieldType.TEXT, true, null, null, "[^;,&=]{1,64}", null, null,
                            "platform.cmd.hint.info")),
            cmd("3022", Group.CONTROL, ONLY_2025, polId(true)),
            cmd("3024", Group.CONTROL, ONLY_2025, polId(true)));

    private static final Map<String, Command> BY_CN = new LinkedHashMap<>();

    static {
        COMMANDS.forEach(c -> BY_CN.put(c.cn(), c));
    }

    private CommandCatalog() {
    }

    public static Optional<Command> find(String cn) {
        return Optional.ofNullable(cn == null ? null : BY_CN.get(cn));
    }

    /** 命令开放规则用的版本：2005 按 2017 的命令表；不认识的为空。 */
    public static String ruleVersion(String version) {
        if (version == null) {
            return null;
        }
        return switch (version) {
            case "2005", V2017 -> V2017;
            case V2025 -> V2025;
            default -> null;
        };
    }

    static List<String> cns() {
        return Arrays.asList(BY_CN.keySet().toArray(new String[0]));
    }
}
