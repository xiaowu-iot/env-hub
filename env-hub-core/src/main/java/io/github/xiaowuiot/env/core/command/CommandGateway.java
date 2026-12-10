package io.github.xiaowuiot.env.core.command;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * 命令网关：把平台下发的 HJ 212 命令送到数采仪，并跟踪 9011（请求应答）→ 数据 → 9012（执行结果）。
 * <p>
 * 单机实现直接写到本节点的连接；集群实现先查数采仪在哪个节点再转发。由接入模块实现，
 * 没有接入角色时没有这个 Bean，平台按「命令下发不可用」处理。
 */
public interface CommandGateway {

    Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

    /**
     * 下发一条命令。
     *
     * @param mn      数采仪编码
     * @param cn      命令编码，如 1012 设置现场机时间、2061 提取小时数据
     * @param params  数据区参数（字段名 → 值），按设备版本组包
     * @param timeout 等执行结果的总超时
     * @return 命令记录 ID 和最终状态；数采仪不在线以 {@code BizException(DEVICE_OFFLINE)} 失败
     */
    CompletableFuture<CommandResult> send(String mn, String cn, Map<String, String> params, Duration timeout);

    /**
     * 命令结果。
     *
     * @param commandId 命令记录 ID
     * @param status    SENT / ACCEPTED / REJECTED / RECEIVING / SUCCESS / FAILED / TIMEOUT
     * @param qnRtn     9011 的请求应答结果
     * @param exeRtn    9012 的执行结果
     */
    record CommandResult(long commandId, String status, Integer qnRtn, Integer exeRtn) {
    }
}
