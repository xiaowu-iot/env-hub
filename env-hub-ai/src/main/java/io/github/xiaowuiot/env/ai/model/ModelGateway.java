package io.github.xiaowuiot.env.ai.model;

import io.github.xiaowuiot.env.ai.AiError;
import io.github.xiaowuiot.env.ai.AiGate;
import io.github.xiaowuiot.env.ai.AiProperties;
import io.github.xiaowuiot.env.ai.Redactor;
import io.github.xiaowuiot.env.ai.log.AiCallLog;
import io.github.xiaowuiot.env.ai.log.AiLogRecorder;
import io.github.xiaowuiot.env.ai.setting.ModelProfileService;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.security.AuthPrincipal;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.Optional;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * 模型调用的统一入口：开关检查 → 取默认模型 → 并发上限（排队）→ 调用 → 记日志 → 错误转成业务异常。
 * 业务代码（AI 辅助、平台助手、运维值守）都只经过这里，不直接碰 {@link ChatClient}。
 */
@Slf4j
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
public class ModelGateway {

    private final AiGate gate;
    private final ModelProfileService profiles;
    private final ChatClient client;
    private final AiLogRecorder logs;
    private final AiProperties props;
    private final Clock clock;
    /** 公平信号量：排队久的先拿到，避免大请求被一直插队 */
    private final Semaphore permits;

    public ModelGateway(AiGate gate, ModelProfileService profiles, ChatClient client, AiLogRecorder logs,
                        AiProperties props, Clock clock) {
        this.gate = gate;
        this.profiles = profiles;
        this.client = client;
        this.logs = logs;
        this.props = props;
        this.clock = clock;
        this.permits = new Semaphore(Math.max(1, props.getModel().getMaxConcurrency()), true);
    }

    /** 现在能不能调模型（开关打开并且有可用的模型）。 */
    public boolean available() {
        return gate.enabled() && profiles.resolve().isPresent();
    }

    /** 当前生效的模型（默认模型）；开关关着或没配时为空。 */
    public Optional<ModelProfile> profile() {
        return gate.enabled() ? profiles.resolve() : Optional.empty();
    }

    /** 给只认 {@link ChatCaller} 的地方（Agent 循环）用。 */
    public ChatCaller caller() {
        return this::call;
    }

    /** 用默认模型调用。 */
    public ChatResponse call(ChatRequest request, StreamListener listener) {
        gate.requireEnabled();
        ModelProfile profile = profiles.resolve()
                .orElseThrow(() -> BizException.i18n(AiError.MODEL_NOT_CONFIGURED, "ai.model.missing"));
        return call(profile, request, listener);
    }

    /** 指定模型调用（连通测试用）。 */
    public ChatResponse call(ModelProfile profile, ChatRequest request, StreamListener listener) {
        gate.requireEnabled();
        acquire();
        long start = System.nanoTime();
        try {
            ChatResponse resp = client.chat(profile, request, listener);
            record(profile, request, listener != null, start, resp.usage(), null);
            if (resp.stopReason() == StopReason.REFUSAL && resp.text().isBlank() && !resp.hasToolCalls()) {
                throw new BizException(AiError.MODEL_REFUSED);
            }
            return resp;
        } catch (ModelCallException e) {
            String message = Redactor.text(String.valueOf(e.getMessage()));
            if (profile.hasKey()) {
                // 有的接口在错误说明里回显 key，日志和页面上都不能出现
                message = message.replace(profile.apiKey().strip(), Redactor.MASK);
            }
            record(profile, request, listener != null, start, TokenUsage.ZERO, message);
            log.warn("模型调用失败：{}（{}）用途 {}：{}", profile.name(), profile.model(), request.purpose(), message);
            throw switch (e.getKind()) {
                case TIMEOUT -> new BizException(AiError.MODEL_TIMEOUT, AiError.MODEL_TIMEOUT.localizedMessage(), e);
                default -> e.getStatus() == 429
                        ? new BizException(AiError.MODEL_BUSY, Messages.get("ai.model.rateLimited", message), e)
                        : new BizException(AiError.MODEL_CALL_FAILED, Messages.get("ai.model.callFailed", message), e);
            };
        } finally {
            permits.release();
        }
    }

    private void acquire() {
        try {
            if (!permits.tryAcquire(props.getModel().getAcquireTimeout().toMillis(), TimeUnit.MILLISECONDS)) {
                throw new BizException(AiError.MODEL_BUSY);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(AiError.MODEL_BUSY);
        }
    }

    private void record(ModelProfile profile, ChatRequest request, boolean streamed, long startNanos, TokenUsage usage,
                        String error) {
        AiCallLog l = new AiCallLog();
        l.setPurpose(request.purpose().name());
        l.setModelId(profile.id());
        l.setProvider(profile.protocol().name());
        l.setModel(profile.model());
        l.setUserId(SecurityContexts.principal().map(AuthPrincipal::userId).orElse(null));
        l.setStreamed(streamed);
        l.setSuccess(error == null);
        l.setDurationMs((System.nanoTime() - startNanos) / 1_000_000);
        l.setInputTokens(usage.input());
        l.setOutputTokens(usage.output());
        l.setError(error == null ? null : error.length() > 480 ? error.substring(0, 480) : error);
        l.setOccurredAt(clock.instant());
        logs.call(l);
    }
}
