package io.github.xiaowuiot.env;

import io.netty.util.concurrent.FastThreadLocalThread;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.datasource.DelegatingDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * 测试用：给数据源套一层，记下在 Netty IO 线程上取数据库连接的调用（线程名 + 调用栈）。
 * 接入层约定 IO 线程上不碰数据库，端到端测试结束时断言一条都没有。
 */
@TestConfiguration(proxyBeanMethods = false)
public class IoThreadJdbcGuard {

    /** 在 IO 线程上取连接的记录。 */
    public static final List<String> VIOLATIONS = new CopyOnWriteArrayList<>();

    @Bean
    static BeanPostProcessor ioThreadJdbcGuardPostProcessor() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String name) {
                if (bean instanceof DataSource ds && !(bean instanceof Guarded)) {
                    return new Guarded(ds);
                }
                return bean;
            }
        };
    }

    static final class Guarded extends DelegatingDataSource {

        Guarded(DataSource target) {
            super(target);
        }

        @Override
        public Connection getConnection() throws SQLException {
            check();
            return super.getConnection();
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            check();
            return super.getConnection(username, password);
        }

        private static void check() {
            Thread t = Thread.currentThread();
            if (t instanceof FastThreadLocalThread) {
                String stack = Arrays.stream(t.getStackTrace()).skip(2).limit(25).map(String::valueOf)
                        .collect(Collectors.joining("\n  "));
                VIOLATIONS.add(t.getName() + "\n  " + stack);
            }
        }
    }
}
