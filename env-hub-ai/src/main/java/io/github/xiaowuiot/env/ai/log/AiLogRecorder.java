package io.github.xiaowuiot.env.ai.log;

import io.github.xiaowuiot.env.ai.AiProperties;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.common.AsyncBatchWriter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * 调用日志异步攒批写库：模型调用、工具调用的路径上不做同步写库，数据库慢也不拖累回答。
 * 每天凌晨按 {@code eh.ai.log-retention-days} 清理。
 */
@Slf4j
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public class AiLogRecorder implements DisposableBean {

    private final AsyncBatchWriter<AiCallLog> calls;
    private final AsyncBatchWriter<AiToolLog> tools;
    private final AiCallLogRepository callRepository;
    private final AiToolLogRepository toolRepository;
    private final TransactionTemplate tx;
    private final AiProperties props;
    private final Clock clock;

    public AiLogRecorder(AiCallLogRepository callRepository, AiToolLogRepository toolRepository, TransactionTemplate tx,
                         AiProperties props, Clock clock) {
        this.callRepository = callRepository;
        this.toolRepository = toolRepository;
        this.tx = tx;
        this.props = props;
        this.clock = clock;
        this.calls = new AsyncBatchWriter<>("ai-call-log", 10_000, 200, Duration.ofMillis(500),
                batch -> tx.executeWithoutResult(s -> callRepository.saveAll(batch)));
        this.tools = new AsyncBatchWriter<>("ai-tool-log", 10_000, 200, Duration.ofMillis(500),
                batch -> tx.executeWithoutResult(s -> toolRepository.saveAll(batch)));
    }

    public void call(AiCallLog entry) {
        calls.offer(entry);
    }

    public void tool(AiToolLog entry) {
        tools.offer(entry);
    }

    /** 每天凌晨清理过期日志。AI 关着时不跑（关着也不会产生新日志）。 */
    @Scheduled(cron = "0 20 3 * * *")
    public void purge() {
        if (!props.isEnabled()) {
            return;
        }
        Instant before = clock.instant().minus(Duration.ofDays(Math.max(1, props.getLogRetentionDays())));
        try {
            Integer a = tx.execute(s -> callRepository.deleteBefore(before));
            Integer b = tx.execute(s -> toolRepository.deleteBefore(before));
            log.info("清理 AI 日志：模型调用 {} 条，工具调用 {} 条", a, b);
        } catch (RuntimeException e) {
            log.warn("清理 AI 日志失败：{}", e.toString());
        }
    }

    @Override
    public void destroy() {
        calls.close();
        tools.close();
    }
}
