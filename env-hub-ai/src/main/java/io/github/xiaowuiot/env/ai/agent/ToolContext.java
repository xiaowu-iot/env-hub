package io.github.xiaowuiot.env.ai.agent;

import io.github.xiaowuiot.env.platform.security.AuthPrincipal;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;

/**
 * 工具执行时的身份。权限和数据权限不放在这里判断，而是靠当前线程的 SecurityContext（平台的 AccessGuard 读它），
 * 这里只带日志、待确认动作需要的信息。
 *
 * @param userId     当前用户，后台任务为空
 * @param allowWrite 能否使用写工具（生成待确认动作）；MCP 密钥默认只读
 */
public record ToolContext(ToolSource source, Long userId, String username, Long conversationId, boolean allowWrite) {

    /** 按当前登录用户构造。 */
    public static ToolContext current(ToolSource source, Long conversationId, boolean allowWrite) {
        AuthPrincipal p = SecurityContexts.principal().orElse(null);
        return new ToolContext(source, p == null ? null : p.userId(), p == null ? "system" : p.username(),
                conversationId, allowWrite);
    }

    public static ToolContext system(ToolSource source) {
        return new ToolContext(source, null, "system", null, true);
    }
}
