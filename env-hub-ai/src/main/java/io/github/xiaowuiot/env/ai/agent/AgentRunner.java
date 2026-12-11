package io.github.xiaowuiot.env.ai.agent;

import io.github.xiaowuiot.env.ai.AiProperties;
import io.github.xiaowuiot.env.ai.Redactor;
import io.github.xiaowuiot.env.ai.model.CallPurpose;
import io.github.xiaowuiot.env.ai.model.ChatCaller;
import io.github.xiaowuiot.env.ai.model.ChatMessage;
import io.github.xiaowuiot.env.ai.model.ChatRequest;
import io.github.xiaowuiot.env.ai.model.ChatResponse;
import io.github.xiaowuiot.env.ai.model.StopReason;
import io.github.xiaowuiot.env.ai.model.TokenUsage;
import io.github.xiaowuiot.env.ai.model.ToolCall;
import io.github.xiaowuiot.env.ai.model.ToolSpec;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.i18n.Messages;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Agent 循环：模型 ↔ 工具多轮，直到模型给出最终回答，或者撞到最大步数 / token 预算 / 超时。
 * <p>
 * 不依赖 Spring，模型和工具都通过接口注入，循环逻辑可以完整单测。每一步通过 sink 推事件（文字增量、工具调用、结果、
 * 确认卡片），结束事件由调用方发（要带会话 ID）。
 * 工具按模型给出的顺序串行执行：调用通常很快，串行能保证身份上下文和日志顺序简单可靠。
 */
@Slf4j
public final class AgentRunner {

    private final ChatCaller caller;
    private final ToolExecutor tools;
    private final AiProperties.Agent config;
    private final Clock clock;

    public AgentRunner(ChatCaller caller, ToolExecutor tools, AiProperties.Agent config, Clock clock) {
        this.caller = caller;
        this.tools = tools;
        this.config = config;
        this.clock = clock;
    }

    /**
     * @param history 之前的消息
     * @param input   本轮用户消息
     */
    public record Task(String system, List<ChatMessage> history, ChatMessage.User input, List<ToolSpec> toolSpecs,
                       ToolContext context) {
    }

    public AgentOutcome run(Task task, Consumer<AgentEvent> sink) {
        List<ChatMessage> messages = new ArrayList<>(task.history());
        messages.add(task.input());
        List<ChatMessage> produced = new ArrayList<>();
        Map<String, Long> actionIds = new LinkedHashMap<>();
        TokenUsage usage = TokenUsage.ZERO;
        Instant deadline = clock.instant().plus(config.getTimeout());
        int maxSteps = Math.max(1, config.getMaxSteps());
        int step = 0;

        while (true) {
            if (clock.instant().isAfter(deadline)) {
                return notice(AgentOutcome.Stop.TIMEOUT, Messages.get("ai.agent.timeout"), step, usage, produced, actionIds);
            }
            if (usage.total() >= config.getTokenBudget()) {
                return notice(AgentOutcome.Stop.TOKEN_BUDGET, Messages.get("ai.agent.tokenBudget"), step, usage,
                        produced, actionIds);
            }
            step++;
            int current = step;
            ChatResponse resp;
            try {
                resp = caller.call(new ChatRequest(CallPurpose.AGENT, task.system(), messages, task.toolSpecs(), false, null),
                        delta -> sink.accept(new AgentEvent.TextDelta(current, delta)));
            } catch (BizException e) {
                sink.accept(new AgentEvent.Failed(e.getError().code(), e.getMessage()));
                return new AgentOutcome(AgentOutcome.Stop.FAILED, "", step, usage, produced, actionIds,
                        e.getError().code(), e.getMessage());
            } catch (RuntimeException e) {
                log.warn("Agent 调用模型出错", e);
                sink.accept(new AgentEvent.Failed(CommonError.INTERNAL.code(), Messages.get("ai.agent.modelError")));
                return new AgentOutcome(AgentOutcome.Stop.FAILED, "", step, usage, produced, actionIds,
                        CommonError.INTERNAL.code(), Messages.get("ai.agent.modelError"));
            }
            usage = usage.plus(resp.usage());
            ChatMessage.Assistant assistant = resp.toMessage();
            messages.add(assistant);
            produced.add(assistant);

            if (resp.stopReason() == StopReason.REFUSAL) {
                return outcome(AgentOutcome.Stop.REFUSED, resp.text().isBlank() ? Messages.get("ai.agent.refused")
                        : resp.text(), step, usage, produced, actionIds);
            }
            if (!resp.hasToolCalls()) {
                AgentOutcome.Stop stop = resp.stopReason() == StopReason.MAX_TOKENS ? AgentOutcome.Stop.TRUNCATED
                        : AgentOutcome.Stop.FINISHED;
                return outcome(stop, resp.text(), step, usage, produced, actionIds);
            }
            if (resp.stopReason() == StopReason.MAX_TOKENS) {
                // 工具参数可能被截断，宁可不执行
                for (ToolCall call : resp.toolCalls()) {
                    ChatMessage.ToolResult r = new ChatMessage.ToolResult(call.id(), call.name(),
                            Messages.get("ai.agent.truncatedTool"), true);
                    messages.add(r);
                    produced.add(r);
                }
                return outcome(AgentOutcome.Stop.TRUNCATED, resp.text() + "\n" + Messages.get("ai.agent.truncatedNote"),
                        step, usage, produced, actionIds);
            }
            for (ToolCall call : resp.toolCalls()) {
                sink.accept(new AgentEvent.ToolStarted(step, call.id(), call.name(), Redactor.tree(call.arguments())));
                Invocation inv = tools.execute(call, task.context());
                Long actionId = inv.action() == null ? null : inv.action().id();
                if (actionId != null) {
                    actionIds.put(call.id(), actionId);
                }
                sink.accept(new AgentEvent.ToolFinished(step, call.id(), call.name(), inv.outcome().name(), inv.summary(),
                        actionId, inv.durationMs()));
                if (inv.action() != null) {
                    sink.accept(new AgentEvent.Confirm(step, call.id(), call.name(), inv.action()));
                }
                ChatMessage.ToolResult r = new ChatMessage.ToolResult(call.id(), call.name(), inv.modelText(), inv.error());
                messages.add(r);
                produced.add(r);
            }
            if (step >= maxSteps) {
                String text = Messages.get("ai.agent.stepLimit", String.valueOf(maxSteps));
                return notice(AgentOutcome.Stop.STEP_LIMIT, text, step, usage, produced, actionIds);
            }
        }
    }

    /** 循环被框架叫停时补一条助手消息，下次打开会话能看到停在哪、为什么停。 */
    private static AgentOutcome notice(AgentOutcome.Stop stop, String text, int steps, TokenUsage usage,
                                       List<ChatMessage> produced, Map<String, Long> actionIds) {
        produced.add(ChatMessage.Assistant.text(text));
        return outcome(stop, text, steps, usage, produced, actionIds);
    }

    private static AgentOutcome outcome(AgentOutcome.Stop stop, String text, int steps, TokenUsage usage,
                                        List<ChatMessage> produced, Map<String, Long> actionIds) {
        return new AgentOutcome(stop, text, steps, usage, produced, actionIds, 0, null);
    }
}
