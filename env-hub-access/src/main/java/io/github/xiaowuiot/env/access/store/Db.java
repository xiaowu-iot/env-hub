package io.github.xiaowuiot.env.access.store;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * 手写 JDBC 的时间约定：TIMESTAMP 列一律存 UTC 的本地时间，和平台（Hibernate {@code hibernate.jdbc.time_zone=UTC}）一致。
 * 不用 {@code java.sql.Timestamp}，它会按 JVM 默认时区换算。
 */
public final class Db {

    private Db() {
    }

    public static LocalDateTime toDb(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    public static Instant time(ResultSet rs, String column) throws SQLException {
        LocalDateTime v = rs.getObject(column, LocalDateTime.class);
        return v == null ? null : v.toInstant(ZoneOffset.UTC);
    }

    /** 可能为空的整数列。 */
    public static Integer integer(ResultSet rs, String column) throws SQLException {
        int v = rs.getInt(column);
        return rs.wasNull() ? null : v;
    }

    public static Long longOrNull(ResultSet rs, String column) throws SQLException {
        long v = rs.getLong(column);
        return rs.wasNull() ? null : v;
    }

    /** 截断到列宽，避免超长的远端地址、错误信息写库失败。 */
    public static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
