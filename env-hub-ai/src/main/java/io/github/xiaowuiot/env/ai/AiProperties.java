package io.github.xiaowuiot.env.ai;

import io.github.xiaowuiot.env.platform.common.OutboundAddressPolicy;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * AI 与 Agent 配置 {@code eh.ai.*}。默认整体关闭；模型（地址、key、模型名）不在这里配，由管理员在后台填，加密存库。
 */
@Data
@ConfigurationProperties(prefix = "eh.ai")
public class AiProperties {

    /** 总开关。关闭时所有 AI 接口返回「未启用」，后台任务不运行，平台其他功能不受影响。 */
    private boolean enabled = false;

    private Model model = new Model();

    /** 调用日志、工具日志保留天数。 */
    private int logRetentionDays = 30;

    /**
     * 模型接口地址的出站检查（防 SSRF）：默认不允许指向本机和内网。本机或内网部署的模型（如 Ollama）
     * 在这里放行，例如 {@code allowed-hosts: [localhost, 127.0.0.1]}。
     */
    private OutboundAddressPolicy.Settings outbound = new OutboundAddressPolicy.Settings();

    private Agent agent = new Agent();
    private Action action = new Action();
    private Mcp mcp = new Mcp();

    @Data
    public static class Model {
        /** 同时进行的模型调用上限：模型接口按并发计费 / 限流，超出的排队。 */
        private int maxConcurrency = 4;
        /** 排队最多等多久，超过返回「模型繁忙」。 */
        private Duration acquireTimeout = Duration.ofSeconds(30);
        /** 一次调用最多尝试几次（只对超时、429、5xx 这类可重试错误重试）。 */
        private int maxAttempts = 3;
        /** 第一次重试前等待，之后翻倍。 */
        private Duration retryBackoff = Duration.ofSeconds(1);
        /** 重试等待的上限（含对端 Retry-After 要求的）。 */
        private Duration maxRetryBackoff = Duration.ofSeconds(20);
        /** 建立连接的超时；整个调用的超时在模型设置里配。 */
        private Duration connectTimeout = Duration.ofSeconds(10);
    }

    @Data
    public static class Agent {
        /** 一轮对话里模型调用的最大次数（每次可能带若干工具调用）。 */
        private int maxSteps = 8;
        /** 一轮对话的 token 预算（输入 + 输出累计），超过就停。 */
        private long tokenBudget = 200_000;
        /** 一轮对话的总时长上限。 */
        private Duration timeout = Duration.ofMinutes(5);
        /** 带给模型的历史消息条数上限。 */
        private int historyMessages = 40;
        /** 单个工具结果给模型看的最大字符数。 */
        private int toolResultMaxChars = 8000;
    }

    @Data
    public static class Action {
        /** 待确认动作的有效期，过期自动作废。 */
        private Duration ttl = Duration.ofMinutes(30);
    }

    @Data
    public static class Mcp {
        /** MCP Server（{@code /mcp}）开关，还要求 {@code eh.ai.enabled=true}。 */
        private boolean enabled = true;
        /** 允许的浏览器来源（Origin 头）。桌面端 / 命令行客户端不带 Origin，不受影响；带了不在名单里的拒绝，防 DNS 重绑定。 */
        private List<String> allowedOrigins = new ArrayList<>();
    }
}
