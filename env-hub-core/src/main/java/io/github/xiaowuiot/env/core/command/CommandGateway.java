package io.github.xiaowuiot.env.core.command;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * 命令网关：把平台下发的 HJ 212 命令送到数采仪，并跟踪 9011（请求应答）→ 数据 → 9012（执行结果）。
 * <p>
 * 单机实现直接写到本节点的连接；集群实现先查数采仪在哪个节点再转发。由接入模块实现，
 * 没有接入角色时没有这个 Bean，平台按「命令下发不可用」处理。返回的 future：
 * <ul>
 *   <li>数采仪不在线：以 {@code BizException(DEVICE_OFFLINE)} 失败</li>
 *   <li>拒绝、执行失败、超时：正常完成，{@link CommandResult#status()} 表示结果</li>
 * </ul>
 */
public interface CommandGateway {

    Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

    /**
     * 下发一条命令。
     *
     * @param mn      数采仪编码
     * @param cn      命令编码，如 1011 提取现场机时间、2061 提取小时数据
     * @param params  数据区参数（字段名 → 值），按设备版本组包
     * @param timeout 收到 9011 之后多久没有回包或执行结果算超时（每收到一包重新计时）
     */
    CompletableFuture<CommandResult> send(String mn, String cn, Map<String, String> params, Duration timeout);

    default CompletableFuture<CommandResult> send(String mn, String cn, Map<String, String> params) {
        return send(mn, cn, params, DEFAULT_TIMEOUT);
    }

    /**
     * 命令结果。
     *
     * @param commandId 命令记录 ID
     * @param qn        请求编码
     * @param status    ACCEPTED / REJECTED / SUCCESS / FAILED / TIMEOUT
     * @param qnRtn     9011 的请求应答结果，没收到为空
     * @param exeRtn    9012 的执行结果，没收到为空
     * @param data      返回的数据（如 1011 的 SystemTime），每包一个「字段 → 值」，因子字段写成 {@code w01018-Rtd}
     */
    record CommandResult(long commandId, String qn, String status, Integer qnRtn, Integer exeRtn,
                         List<Map<String, String>> data) {

        public CommandResult {
            data = data == null ? List.of() : List.copyOf(data);
        }

        public boolean success() {
            return "SUCCESS".equals(status);
        }
    }
}
