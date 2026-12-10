package io.github.xiaowuiot.env.platform.common;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * 手写 JDBC 时的时间约定：TIMESTAMP 列一律存 UTC 的本地时间，和 Hibernate 的
 * {@code hibernate.jdbc.time_zone=UTC} 一致；不用 {@code java.sql.Timestamp}，它会按 JVM 默认时区换算。
 */
public final class DbTimes {

    private DbTimes() {
    }

    public static LocalDateTime toDb(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    public static Instant fromDb(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    public static Instant get(ResultSet rs, String column) throws SQLException {
        return fromDb(rs.getObject(column, LocalDateTime.class));
    }
}
