package io.github.xiaowuiot.env.ai.assist.diagnosis;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 诊断一台数采仪时收集到的事实。规则只看这些，不碰数据库和网络，方便单测；也原样作为结果里的 facts 返回、交给讲解。
 * 这里没有访问密码、密钥：密码只以「登记了没有」「报文里的对不对」出现，密钥只有指纹和时间。
 *
 * @param status             台账状态 ACTIVE / DISABLED / PENDING_ACTIVATION
 * @param registeredVersion  登记的版本 AUTO / 2005 / 2017 / 2025
 * @param detectedVersion    接入层识别到的版本
 * @param encryptMode        NONE / OPTIONAL / REQUIRED
 * @param passwordRegistered 台账登记了访问密码
 * @param state              设备状态（接入节点写的），从来没连上过为空
 * @param keys               密钥：INITIAL / CURRENT / PREVIOUS 的指纹和时间
 * @param frames             最近报文的统计
 * @param onlineLogs         上下线记录，新的在前
 * @param commands           命令记录，新的在前
 * @param pending            未登记列表里 MN 只差大小写的记录
 * @param flags              最近 24 小时小时数据的标记分布，按因子
 * @param unknownPolicy      未登记设备的处理策略 PENDING / REJECT / AUTO_CREATE
 * @param accessPort         数采仪接入端口
 * @param keyRemindDays      密钥到期前几天开始提醒
 */
public record AccessFacts(long dauId, String mn, String status, String registeredVersion, String detectedVersion,
                          String encryptMode, boolean passwordRegistered, Instant registeredAt, StateFacts state,
                          List<KeyFacts> keys, FrameDigest.Stats frames, List<OnlineEvent> onlineLogs,
                          List<CommandFacts> commands, List<PendingFacts> pending, List<FlagFacts> flags,
                          String unknownPolicy, Integer accessPort, int keyRemindDays, Instant now) {

    public AccessFacts {
        keys = keys == null ? List.of() : List.copyOf(keys);
        frames = frames == null ? FrameDigest.Stats.none() : frames;
        onlineLogs = onlineLogs == null ? List.of() : List.copyOf(onlineLogs);
        commands = commands == null ? List.of() : List.copyOf(commands);
        pending = pending == null ? List.of() : List.copyOf(pending);
        flags = flags == null ? List.of() : List.copyOf(flags);
    }

    /**
     * @param clockOffsetMs   1011 回的现场机时间减平台时间（毫秒）
     * @param decryptFailedAt 最近一次收到解不开的密文
     * @param clockAnomalyAt  最近一次上行数据的 DataTime 超出合理范围（没入库）的收到时间
     * @param clockAnomalyValue 那条数据的 DataTime
     */
    public record StateFacts(boolean online, int connections, Instant lastSeen, Instant connectedAt, String remoteAddr,
                             String protocolVersion, boolean encrypted, Instant lastRtdAt, Instant lastMinuteAt,
                             Instant lastHourAt, Instant lastDayAt, Instant bootAt, Long clockOffsetMs,
                             Instant decryptFailedAt, Instant clockAnomalyAt, String clockAnomalyValue) {

        /** 不带时钟异常的（没有这两列的老数据、测试）。 */
        public StateFacts(boolean online, int connections, Instant lastSeen, Instant connectedAt, String remoteAddr,
                          String protocolVersion, boolean encrypted, Instant lastRtdAt, Instant lastMinuteAt,
                          Instant lastHourAt, Instant lastDayAt, Instant bootAt, Long clockOffsetMs,
                          Instant decryptFailedAt) {
            this(online, connections, lastSeen, connectedAt, remoteAddr, protocolVersion, encrypted, lastRtdAt,
                    lastMinuteAt, lastHourAt, lastDayAt, bootAt, clockOffsetMs, decryptFailedAt, null, null);
        }
    }

    /** @param updatedAt 这一行最后改动的时间（换钥、重置） */
    public record KeyFacts(String kind, String fingerprint, String skCreateTime, Instant expiresAt, Instant retiredAt,
                           Instant updatedAt) {
    }

    public record OnlineEvent(Instant onlineAt, Instant offlineAt, String reason, String remoteAddr) {
    }

    /** @param status SENT / ACCEPTED / REJECTED / RECEIVING / SUCCESS / FAILED / TIMEOUT / ERROR */
    public record CommandFacts(String cn, String status, Integer qnRtn, Integer exeRtn, Instant sentAt,
                               Instant finishedAt, String error) {
    }

    /** @param status NEW / IGNORED / REGISTERED */
    public record PendingFacts(String mn, String status, Instant firstSeen, Instant lastSeen, long frameCount,
                               String remoteAddr) {
    }

    /** @param byFlag 标记 → 条数（没有标记记为 N） */
    public record FlagFacts(String factorCode, int total, Map<String, Integer> byFlag) {
    }
}
