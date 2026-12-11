package io.github.xiaowuiot.env.ai.agent;

import io.github.xiaowuiot.env.ai.model.ToolSpec;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.security.AccessGuard;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 工具登记表：容器里所有 {@link AgentTool} Bean 自动登记。新增工具 = 写一个 Bean，平台助手和 MCP 同时可用。
 */
@Slf4j
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public class ToolRegistry {

    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]{1,63}");

    private final Map<String, AgentTool> tools = new LinkedHashMap<>();
    private final AccessGuard guard;

    public ToolRegistry(List<AgentTool> list, AccessGuard guard) {
        this.guard = guard;
        list.stream().sorted(Comparator.comparing(AgentTool::name)).forEach(t -> {
            if (!NAME.matcher(t.name()).matches()) {
                throw new IllegalStateException("工具名不合法（小写字母、数字、下划线）：" + t.name());
            }
            if (tools.putIfAbsent(t.name(), t) != null) {
                throw new IllegalStateException("工具重名：" + t.name());
            }
        });
        log.info("Agent 工具 {} 个：{}", tools.size(), tools.keySet());
    }

    public Optional<AgentTool> find(String name) {
        return Optional.ofNullable(tools.get(name));
    }

    public List<AgentTool> all() {
        return List.copyOf(tools.values());
    }

    /** 当前身份能用的工具：模块可用、有权限点、写工具要求 allowWrite。没权限的工具不出现在列表里。 */
    public List<AgentTool> usable(ToolContext ctx) {
        return tools.values().stream()
                .filter(AgentTool::available)
                .filter(t -> t.readOnly() || ctx.allowWrite())
                .filter(t -> guard.hasPermission(t.permission()))
                .toList();
    }

    /** 给模型的工具定义，说明按当前语言（资源文件 {@code ai.tool.<名字>.description}，没有时用工具自带的）。 */
    public static List<ToolSpec> specs(List<AgentTool> tools) {
        return tools.stream().map(t -> new ToolSpec(t.name(), description(t), t.inputSchema())).toList();
    }

    public static String description(AgentTool t) {
        return Messages.getOrDefault("ai.tool." + t.name() + ".description", t.description());
    }
}
