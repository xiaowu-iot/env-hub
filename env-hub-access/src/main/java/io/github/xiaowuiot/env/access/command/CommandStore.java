package io.github.xiaowuiot.env.access.command;

import java.time.Instant;
import java.util.Map;

/**
 * 命令记录（{@code eh_command_record}）和时间线（{@code eh_command_event}）的写入。没有数据库时用 {@link #NONE}，
 * 只发事件不落库。实现不能在调用线程上等数据库（时间线事件在 Netty IO 线程上产生）。
 */
public interface CommandStore {

    /** 命令发出：插入一条记录。参数里的密钥已经打码。 */
    void sent(NewCommand command);

    /** 命令还在进行：收到 9011 准备执行（ACCEPTED）、开始回传数据（RECEIVING）。已结束的不再改。 */
    default void progress(Progress progress) {
    }

    /** 时间线上的一步。 */
    default void event(Event event) {
    }

    /** 命令结束（成功、失败、拒绝、超时、出错）。 */
    void finished(Finished result);

    /**
     * 命令执行成功后同步到台账：1000 超时和重发、1062 实时间隔、1064 分钟间隔写进数采仪档案，1011 的现场机时间和
     * 平台时间的差写进设备状态。
     *
     * @param params        下发的参数（原样）
     * @param clockOffsetMs 1011 回的现场机时间减平台时间，其他命令为空
     */
    default void applied(String mn, String cn, Map<String, String> params, Long clockOffsetMs) {
    }

    CommandStore NONE = new CommandStore() {
        @Override
        public void sent(NewCommand command) {
        }

        @Override
        public void finished(Finished result) {
        }
    };

    /**
     * @param payload 下发参数（NewSK、NewPW 已打码）
     * @param source  WEB / API / AI / AUTO
     */
    record NewCommand(long id, Long dauId, String mn, String cn, String version, Map<String, String> payload,
                      String source, String operator, Instant sentAt) {
    }

    /**
     * @param status     ACCEPTED / RECEIVING
     * @param acceptedAt 收到 9011（准备执行）的时间，没收到为空
     */
    record Progress(long id, String qn, String status, Integer qnRtn, int dataCount, Instant acceptedAt) {
    }

    /**
     * @param kind    SENT / RESENT / QN_RTN / DATA / EXE_RTN / TIMEOUT / ERROR
     * @param summary 一句话（报文里的写法，不分语言），如 {@code QnRtn=1}
     * @param data    字段 → 值，没有为空
     */
    record Event(long commandId, Instant at, String kind, String summary, Map<String, String> data) {
    }

    /**
     * @param status   ACCEPTED / REJECTED / SUCCESS / FAILED / NO_DATA / TIMEOUT / ERROR
     * @param attempts 发送次数（含重发）
     * @param error    出错原因，正常结束为空
     */
    record Finished(long id, String qn, String status, Integer qnRtn, Integer exeRtn, int attempts, int dataCount,
                    String error, Instant acceptedAt, Instant finishedAt) {
    }
}
