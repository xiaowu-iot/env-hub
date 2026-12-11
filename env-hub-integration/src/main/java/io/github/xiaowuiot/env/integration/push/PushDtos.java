package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.integration.support.SiteScope;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 推送中心接口的请求和返回体。
 */
public final class PushDtos {

    private PushDtos() {
    }

    /**
     * 新建 / 修改推送目标。
     *
     * @param config      目标配置，秘密字段传打码值或空表示不改
     * @param rateLimit   每秒最多投递几条，0 不限
     * @param maxAttempts 总投递次数上限，超过进死信
     */
    public record TargetForm(@NotBlank @Size(max = 64) String name, @NotNull PushTargetConfig config, Boolean enabled,
                             @Min(0) @Max(100_000) Integer rateLimit, @Min(1) @Max(100) Integer maxAttempts,
                             @Size(max = 255) String remark) {
    }

    /**
     * 推送目标（秘密字段已打码）及运行状态。
     */
    public record TargetView(Long id, String name, String type, PushTargetConfig config, boolean enabled, int rateLimit,
                             int maxAttempts, String remark, long subscriptions, Instant createdAt, Instant updatedAt,
                             PushDispatcher.Runtime runtime) {
    }

    /**
     * 测试连通的结果。
     *
     * @param latencyMs 实际投递耗时
     * @param detail    成功时是对端的响应概要，失败时是原因
     */
    public record TestResult(boolean success, long latencyMs, String detail, String messageId) {
    }

    /**
     * 新建 / 修改订阅。
     *
     * @param eventTypes  数据类型编码（事件类型），见 {@code GET /api/v1/push/data-types}
     * @param scope       站点范围
     * @param factorCodes 只推这些因子（监测数据类），空表示全部
     * @param periods     统计数据只推这些周期：MINUTE / HOUR / DAY，空表示全部
     * @param filters     过滤条件，多个之间是「并且」
     * @param template    字段模板，空表示标准报文
     */
    public record SubscriptionForm(@NotBlank @Size(max = 64) String name, @NotNull Long targetId,
                                   @NotEmpty Set<String> eventTypes, @NotNull SiteScope scope,
                                   @Size(max = 200) Set<@NotBlank @Size(max = 16) String> factorCodes,
                                   Set<String> periods, List<@Valid FilterCondition> filters,
                                   @Valid PushTemplate template, Boolean enabled, @Size(max = 255) String remark) {
    }

    public record SubscriptionView(Long id, String name, Long targetId, String targetName, Set<String> eventTypes,
                                   SiteScope scope, Set<String> factorCodes, Set<String> periods,
                                   List<FilterCondition> filters, PushTemplate template, boolean enabled,
                                   String remark, Instant createdAt, Instant updatedAt) {
    }

    /**
     * 预览：拿一条该类型的样例事件，按因子、过滤条件和模板渲染。
     */
    public record PreviewRequest(@NotBlank String eventType, Set<String> factorCodes,
                                 List<@Valid FilterCondition> filters, @Valid PushTemplate template) {
    }

    /**
     * @param matched  样例事件是否通过因子和过滤条件
     * @param standard 标准报文
     * @param rendered 按模板渲染后实际会推送的报文（没通过时也给出，方便看模板效果）
     */
    public record PreviewResult(boolean matched, Map<String, Object> standard, Map<String, Object> rendered) {
    }

    /**
     * 数据类型说明。
     *
     * @param code       订阅、报文里用的编码（{@code EventType.code()}）
     * @param label      当前语言的名称
     * @param sampleData 这种事件标准报文里 data 的样例
     */
    public record DataTypeView(String code, String label, Map<String, Object> sampleData) {
    }

    /**
     * 按时间段重新投递死信（按进死信的时间）。
     */
    public record RedeliverRequest(Long targetId, @NotNull Instant from, @NotNull Instant to) {
    }

    public record RedeliverResult(int count) {
    }

    /**
     * 按时段补推：从库里重放这段时间的监测数据给一个订阅。
     *
     * @param dataTypes 要补的数据：data.rtd / data.stat，空表示订阅里有的这两类都补
     * @param begin     数据时间不早于
     * @param end       数据时间早于
     */
    public record ReplayRequest(@NotNull Long subscriptionId, Set<String> dataTypes, @NotNull Instant begin,
                                @NotNull Instant end) {
    }

    /**
     * @param queued    进了投递队列的条数
     * @param truncated 超过单次上限，后面的没补（缩小时间段再补）
     */
    public record ReplayResult(int queued, boolean truncated) {
    }

    /**
     * 推送统计汇总。
     *
     * @param minutes 每分钟的成功、失败、死信、落库条数和平均耗时
     */
    public record StatsView(Long targetId, Instant from, Instant to, long success, long failure, long dead,
                            long spilled, double avgLatencyMs, List<PushStatStore.Minute> minutes) {
    }
}
