package io.github.xiaowuiot.env.ai.agent.chat;

import io.github.xiaowuiot.env.ai.AiError;
import io.github.xiaowuiot.env.ai.AiProperties;
import io.github.xiaowuiot.env.ai.Redactor;
import io.github.xiaowuiot.env.ai.agent.AgentEvent;
import io.github.xiaowuiot.env.ai.agent.AgentOutcome;
import io.github.xiaowuiot.env.ai.agent.AgentPrompts;
import io.github.xiaowuiot.env.ai.agent.AgentRunner;
import io.github.xiaowuiot.env.ai.agent.AiSecurity;
import io.github.xiaowuiot.env.ai.agent.ToolContext;
import io.github.xiaowuiot.env.ai.agent.ToolInvoker;
import io.github.xiaowuiot.env.ai.agent.ToolRegistry;
import io.github.xiaowuiot.env.ai.agent.ToolSource;
import io.github.xiaowuiot.env.ai.model.ChatMessage;
import io.github.xiaowuiot.env.ai.model.ModelGateway;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.security.AuthPrincipal;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Clock;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 平台助手对话：在虚拟线程里跑 Agent 循环（带着当前用户的身份和语言），过程事件经 SSE 推给前端，结束后存库。
 * 同一会话同时只允许一轮在跑，否则历史会交错。
 * <p>
 * 用户消息先打码再发给模型、再存库：用户把带访问密码的报文贴进来，密码也不会出去。
 */
@Slf4j
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class AgentChatService {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final ConversationService conversations;
    private final ModelGateway gateway;
    private final ToolRegistry registry;
    private final ToolInvoker invoker;
    private final AiProperties props;
    private final ZoneId zone;
    private final Clock clock;
    private final Set<Long> running = ConcurrentHashMap.newKeySet();

    public SseEmitter chat(Long conversationId, String rawMessage) {
        if (!gateway.available()) {
            throw BizException.i18n(AiError.MODEL_NOT_CONFIGURED, "ai.model.missing");
        }
        String message = Redactor.text(rawMessage);
        AuthPrincipal user = SecurityContexts.requirePrincipal();
        AiConversation conversation = conversationId == null ? conversations.start(user.userId(), message)
                : conversations.owned(conversationId, user.userId());
        long id = conversation.getId();
        if (!running.add(id)) {
            throw new BizException(AiError.CONVERSATION_BUSY);
        }
        SseEmitter emitter = new SseEmitter(props.getAgent().getTimeout().plusSeconds(30).toMillis());
        try {
            List<ChatMessage> history = conversations.history(id);
            AiSecurity.startVirtual("eh-ai-chat-" + id, () -> run(emitter, conversation, user, history, message));
        } catch (RuntimeException e) {
            running.remove(id);
            throw e;
        }
        return emitter;
    }

    private void run(SseEmitter emitter, AiConversation conversation, AuthPrincipal user, List<ChatMessage> history,
                     String message) {
        long id = conversation.getId();
        AtomicBoolean clientGone = new AtomicBoolean();
        AgentEvent done = new AgentEvent.Done(id, AgentOutcome.Stop.FAILED.name(), "", 0, 0, 0);
        try {
            send(emitter, new AgentEvent.Started(id, conversation.getTitle()), clientGone);
            ToolContext ctx = ToolContext.current(ToolSource.AGENT, id, true);
            String note = Messages.get("ai.chat.note", TIME.format(clock.instant().atZone(zone)), zone.getId(),
                    user.displayName() == null || user.displayName().isBlank() ? user.username() : user.displayName());
            AgentRunner runner = new AgentRunner(gateway.caller(), invoker, props.getAgent(), clock);
            AgentOutcome outcome = runner.run(new AgentRunner.Task(AgentPrompts.system(), history,
                            ChatMessage.User.text(note + "\n" + message), ToolRegistry.specs(registry.usable(ctx)), ctx),
                    event -> send(emitter, event, clientGone));
            conversations.append(id, message, note, outcome.produced(), outcome.actionIds(), outcome.usage());
            done = new AgentEvent.Done(id, outcome.stop().name(), outcome.text(), outcome.steps(),
                    outcome.usage().input(), outcome.usage().output());
            log.info("助手会话 {}（{}）一轮结束：{}，{} 步，token {}/{}", id, user.username(), outcome.stop(),
                    outcome.steps(), outcome.usage().input(), outcome.usage().output());
        } catch (RuntimeException e) {
            log.warn("助手会话 {} 出错", id, e);
            send(emitter, new AgentEvent.Failed(e instanceof BizException b ? b.getError().code() : 500,
                    e instanceof BizException ? e.getMessage() : Messages.get("ai.chat.failed")), clientGone);
        } finally {
            running.remove(id);
            send(emitter, done, clientGone);
            if (!clientGone.get()) {
                emitter.complete();
            }
        }
    }

    /** 前端断开不影响本轮继续跑完并存库，只是不再推送。 */
    private static void send(SseEmitter emitter, AgentEvent event, AtomicBoolean clientGone) {
        if (clientGone.get()) {
            return;
        }
        try {
            emitter.send(SseEmitter.event().name(event.name()).data(event, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException e) {
            clientGone.set(true);
        }
    }
}
