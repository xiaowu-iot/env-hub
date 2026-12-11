package io.github.xiaowuiot.env.platform.notify;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.model.AlarmInfo;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 消息模板：{@code {占位符}} 替换成报警字段，不认识的占位符原样保留。
 * <p>
 * 可用占位符：siteName mn factor type typeName level levelName value limit time endTime detail event status
 */
public final class MessageTemplate {

    /** 默认标题模板，按当前语言（后台线程里是平台默认语言）。 */
    public static String defaultTitle() {
        return Messages.get("platform.notify.defaultTitle");
    }

    public static String defaultContent() {
        return Messages.get("platform.notify.defaultContent");
    }

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([a-zA-Z]+)}");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private MessageTemplate() {
    }

    public static String render(String template, AlarmInfo alarm, boolean closed, ZoneId zone) {
        return render(template, alarm, closed ? Stage.CLOSED : Stage.RAISED, zone);
    }

    /** 通知的是报警的哪一步。 */
    public enum Stage {
        RAISED("alarm.raised"), RECOVERED("alarm.recovered"), CLOSED("alarm.closed");

        private final String event;

        Stage(String event) {
            this.event = event;
        }

        public String event() {
            return event;
        }
    }

    public static String render(String template, AlarmInfo alarm, Stage stage, ZoneId zone) {
        Map<String, String> values = values(alarm, stage, zone);
        Matcher m = PLACEHOLDER.matcher(template);
        StringBuilder out = new StringBuilder(template.length() + 64);
        while (m.find()) {
            String v = values.get(m.group(1));
            m.appendReplacement(out, Matcher.quoteReplacement(v != null ? v : m.group()));
        }
        m.appendTail(out);
        return out.toString();
    }

    static Map<String, String> values(AlarmInfo a, Stage stage, ZoneId zone) {
        boolean ended = stage != Stage.RAISED;
        Map<String, String> v = new HashMap<>();
        v.put("siteName", a.device().displayName());
        v.put("mn", a.device().mn());
        v.put("factor", dash(a.factorCode()));
        v.put("type", a.type());
        v.put("typeName", a.typeName());
        v.put("level", String.valueOf(a.level()));
        v.put("levelName", levelName(a.level()));
        v.put("value", dash(a.value()));
        v.put("limit", dash(a.limitValue()));
        v.put("time", a.startedAt() == null ? "" : TIME.format(a.startedAt().atZone(zone)));
        v.put("endTime", ended && a.endedAt() != null ? " ~ " + TIME.format(a.endedAt().atZone(zone)) : "");
        v.put("detail", dash(a.detail()));
        v.put("event", stage.event());
        v.put("status", switch (stage) {
            case RAISED -> "";
            case RECOVERED -> Messages.get("platform.notify.recoveredSuffix");
            case CLOSED -> Messages.get("platform.notify.closedSuffix");
        });
        return v;
    }

    /** 级别名称：1 提示 2 一般 3 严重 4 紧急。 */
    static String levelName(int level) {
        return Messages.getOrDefault("platform.alarm.level." + level, String.valueOf(level));
    }

    private static String dash(String s) {
        return s == null || s.isBlank() ? "-" : s;
    }
}
