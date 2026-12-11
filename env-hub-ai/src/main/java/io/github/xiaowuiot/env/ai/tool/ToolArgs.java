package io.github.xiaowuiot.env.ai.tool;

import io.github.xiaowuiot.env.ai.agent.SchemaValidator;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.ledger.DauService;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;

/**
 * 工具参数的取值和换算：时间、条数上限、数采仪（ID 或 MN）。模型给的参数不可信，取不出来就报清楚原因，让模型改了再试。
 */
final class ToolArgs {

    private static final DateTimeFormatter LOCAL = DateTimeFormatter.ofPattern("yyyy-MM-dd[ HH:mm[:ss]]");

    private ToolArgs() {
    }

    static String text(JsonNode args, String name) {
        JsonNode v = args.get(name);
        if (v == null || v.isNull()) {
            return null;
        }
        String s = v.isString() ? v.stringValue().strip() : v.toString();
        return s.isEmpty() ? null : s;
    }

    static String upper(JsonNode args, String name) {
        String s = text(args, name);
        return s == null ? null : s.toUpperCase(Locale.ROOT);
    }

    /** 整数参数；写成字符串的整数也认（平台输出的 ID 是字符串，模型常照抄）。参数已经过 schema 校验。 */
    static Long number(JsonNode args, String name) {
        JsonNode v = args.get(name);
        if (v == null || v.isNull()) {
            return null;
        }
        if (SchemaValidator.integerText(v)) {
            return Long.parseLong(v.stringValue().strip());
        }
        return v.isNumber() ? v.asLong() : null;
    }

    static int limit(JsonNode args, int defaultValue, int max) {
        Long v = number(args, "limit");
        return v == null ? defaultValue : (int) Math.max(1, Math.min(v, max));
    }

    /**
     * 时间参数：ISO-8601（带时区，如 2026-12-11T08:00:00+08:00），或者不带时区的 {@code yyyy-MM-dd HH:mm}（按平台时区）。
     */
    static Instant time(JsonNode args, String name, ZoneId zone) {
        String s = text(args, name);
        if (s == null) {
            return null;
        }
        try {
            return OffsetDateTime.parse(s).toInstant();
        } catch (DateTimeParseException ignored) {
            // 换下一种写法
        }
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException ignored) {
            // 换下一种写法
        }
        try {
            return LocalDateTime.parse(s).atZone(zone).toInstant();
        } catch (DateTimeParseException ignored) {
            // 换下一种写法
        }
        try {
            var parsed = LOCAL.parseBest(s, LocalDateTime::from, LocalDate::from);
            LocalDateTime t = parsed instanceof LocalDateTime l ? l : ((LocalDate) parsed).atStartOfDay();
            return t.atZone(zone).toInstant();
        } catch (DateTimeParseException e) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "ai.tool.badTime", name, s);
        }
    }

    /** 按 dauId 或 mn 找数采仪（数据范围由台账服务检查）。 */
    static DauService.DauView dau(DauService daus, JsonNode args) {
        Long id = number(args, "dauId");
        if (id != null) {
            return daus.get(id);
        }
        String mn = text(args, "mn");
        if (mn == null) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "ai.tool.dauRequired");
        }
        List<DauService.DauView> found = daus.page(new DauService.DauQuery(mn, null, null, null, null),
                PageQuery.of(1, 20)).items().stream().filter(d -> mn.equalsIgnoreCase(d.mn())).toList();
        if (found.isEmpty()) {
            throw BizException.notFound(Messages.get("ai.tool.dau", mn));
        }
        return found.getFirst();
    }
}
