package io.github.xiaowuiot.env.core.command;

import io.github.xiaowuiot.env.core.common.BizException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * 命令网关：把平台下发的 HJ 212 命令送到数采仪，并跟踪 9011（请求应答）→ 数据 → 9012（执行结果）。
 * 每条命令落一条命令记录（来源、操作人、全过程状态）。
 * <p>
 * 单机实现直接写到本节点的连接；集群实现先查数采仪在哪个节点再转发。由接入模块实现，
 * 没有接入角色时没有这个 Bean，平台按「命令下发不可用」处理。
 * <ul>
 *   <li>{@link #submit}：数采仪不在线直接抛 {@code BizException(DEVICE_OFFLINE)}；下发后立即返回命令记录 ID，结果异步</li>
 *   <li>结果的 future：拒绝、执行失败、超时都正常完成，{@link CommandResult#status()} 表示结果</li>
 * </ul>
 */
public interface CommandGateway {

    Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

    /** 命令从哪来。 */
    enum Source {
        /** 管理后台页面 */
        WEB,
        /** 开放接口、接入节点的运维接口 */
        API,
        /** AI 助手、运维值守 */
        AI,
        /** 平台自动发起（现场机请求换钥、补采、到期换钥） */
        AUTO
    }

    /**
     * @param operator 操作人用户名，自动发起的为 {@code system}
     */
    record Origin(Source source, String operator) {

        public static final Origin SYSTEM = new Origin(Source.AUTO, "system");

        public Origin {
            source = source == null ? Source.AUTO : source;
            operator = operator == null || operator.isBlank() ? "system" : operator;
        }
    }

    /**
     * 已经发出去的命令。
     *
     * @param commandId 命令记录 ID，可以用它查记录
     * @param result    最终结果
     */
    record Submitted(long commandId, CompletableFuture<CommandResult> result) {
    }

    /**
     * 下发一条命令。
     *
     * @param mn      数采仪编码
     * @param cn      命令编码，如 1011 提取现场机时间、2061 提取小时数据
     * @param params  数据区参数（字段名 → 值），按设备版本组包
     * @param timeout 收到 9011 之后多久没有回包或执行结果算超时（每收到一包重新计时），null 用接入配置的默认值
     * @throws BizException 数采仪不在线（DEVICE_OFFLINE）
     */
    Submitted submit(String mn, String cn, Map<String, String> params, Duration timeout, Origin origin);

    /**
     * 下发命令，只要结果。数采仪不在线时 future 以 {@code BizException(DEVICE_OFFLINE)} 失败。
     */
    default CompletableFuture<CommandResult> send(String mn, String cn, Map<String, String> params, Duration timeout) {
        try {
            return submit(mn, cn, params, timeout, Origin.SYSTEM).result();
        } catch (BizException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    default CompletableFuture<CommandResult> send(String mn, String cn, Map<String, String> params) {
        return send(mn, cn, params, null);
    }

    /**
     * 平台主动换钥（2025，附录 C.8）：生成新密钥，用当前密钥加密下发 1014，发到这台数采仪当前的连接；
     * 现场机回 9012 成功后换上新密钥，原密钥留作过渡。新密钥不出现在命令记录、日志和返回值里。
     *
     * @throws BizException 不在线、没有登记密钥
     */
    Submitted rotateKey(String mn, Origin origin);

    /**
     * 修改现场机访问密码（1072）：下发 NewPW，现场机回 9012 执行成功后接入层马上改用新密码校验；台账里的密码由调用方
     * 在成功后更新，失败不改。新密码不出现在命令记录、日志和返回值里。
     *
     * @throws BizException 不在线
     */
    default Submitted changePassword(String mn, String newPassword, Origin origin) {
        throw new UnsupportedOperationException("changePassword");
    }

    /** 现在在线、等着赋码的 2025 数采仪（发了 1001、MN 为空）。 */
    List<ActivationCandidate> pendingActivations();

    /**
     * 联网激活赋码（6.8、附录 C.3）：登记数采仪（新 MN、站点、密码、加密要求、初始密钥），从发 1001 的那条连接下发 1002；
     * 执行失败时登记恢复原样。
     *
     * @throws BizException 不在待激活表里（NOT_FOUND）、同一硬件序号在多条连接上或 MN 已登记且没确认覆盖（CONFLICT）
     */
    Submitted activate(ActivationOrder order, Origin origin);

    /**
     * 一条待激活记录。
     *
     * @param connectionId 连接标识：同一个硬件序号出现在几条连接上时用它区分
     * @param macs         网卡物理地址 i23007~i23009
     */
    record ActivationCandidate(String connectionId, String hardwareSn, String cpuId, List<String> macs, String version,
                               String remoteAddress, Instant receivedAt) {

        public ActivationCandidate {
            macs = macs == null ? List.of() : List.copyOf(macs);
        }
    }

    /**
     * 赋码。
     *
     * @param connectionId 指定连接（核对过远端地址的那条），空表示按硬件序号找（只有一条时）
     * @param encryptMode  NONE / OPTIONAL / REQUIRED，空时有初始密钥按 REQUIRED、没有按 OPTIONAL
     * @param initialKey   初始密钥（16 个字符），数采仪加密上传时必须登记
     * @param reactivate   MN 已登记时是否覆盖（重新激活）
     */
    record ActivationOrder(String hardwareSn, String connectionId, String mn, String password, String encryptMode,
                           String initialKey, Long siteId, boolean reactivate) {

        @Override
        public String toString() {
            // 不把初始密钥、密码带进日志
            return "ActivationOrder[hardwareSn=" + hardwareSn + ", connectionId=" + connectionId + ", mn=" + mn
                    + ", encryptMode=" + encryptMode + ", siteId=" + siteId + ", reactivate=" + reactivate + "]";
        }
    }

    /**
     * 命令结果。
     *
     * @param commandId 命令记录 ID
     * @param qn        请求编码
     * @param status    ACCEPTED / REJECTED / SUCCESS / FAILED / NO_DATA（9012 回 100 没有数据）/ TIMEOUT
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
