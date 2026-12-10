package io.github.xiaowuiot.env.access.command;

import java.time.Instant;
import java.util.Map;

/**
 * 命令记录（{@code eh_command_record}）的写入。没有数据库时用 {@link #NONE}，只发事件不落库。
 */
public interface CommandStore {

    /** 命令发出：插入一条记录。参数里的密钥已经打码。 */
    void sent(NewCommand command);

    /** 命令结束（成功、失败、拒绝、超时、出错）。 */
    void finished(Finished result);

    CommandStore NONE = new CommandStore() {
        @Override
        public void sent(NewCommand command) {
        }

        @Override
        public void finished(Finished result) {
        }
    };

    /**
     * @param payload 下发参数（NewSK 已打码）
     * @param source  WEB / API / AI / AUTO
     */
    record NewCommand(long id, Long dauId, String mn, String cn, String version, Map<String, String> payload,
                      String source, String operator, Instant sentAt) {
    }

    /**
     * @param status   ACCEPTED / REJECTED / SUCCESS / FAILED / TIMEOUT / ERROR
     * @param attempts 发送次数（含重发）
     * @param error    出错原因，正常结束为空
     */
    record Finished(long id, String qn, String status, Integer qnRtn, Integer exeRtn, int attempts, int dataCount,
                    String error, Instant acceptedAt, Instant finishedAt) {
    }
}
