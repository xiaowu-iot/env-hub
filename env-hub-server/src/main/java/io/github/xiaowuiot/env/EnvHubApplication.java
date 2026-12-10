package io.github.xiaowuiot.env;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * env-hub 入口。各模块的组件都在 {@code io.github.xiaowuiot.env} 下，按 {@code eh.roles} 条件装配。
 */
@EnableScheduling
@ConfigurationPropertiesScan
@SpringBootApplication
public class EnvHubApplication {

    public static void main(String[] args) {
        SpringApplication.run(EnvHubApplication.class, args);
    }
}
