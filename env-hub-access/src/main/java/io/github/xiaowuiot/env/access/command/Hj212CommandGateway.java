package io.github.xiaowuiot.env.access.command;

import io.github.xiaowuiot.env.access.Hj212AccessService;
import io.github.xiaowuiot.env.access.registry.DeviceRegistry;
import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.server.Hj212CommandSender;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Request;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;

/**
 * 命令网关（core {@link CommandGateway} 的单机实现）：交给协议库的 {@link Hj212CommandSender}，由它按设备版本组包、
 * 等 9011、超时重发、收回包、等 9012。命令状态变化发 COMMAND_UPDATE 事件；命令记录落库在命令中心做。
 */
public class Hj212CommandGateway implements CommandGateway {

    private final Hj212AccessService access;
    private final DeviceRegistry registry;
    private final EventBus bus;
    private final Clock clock;

    public Hj212CommandGateway(Hj212AccessService access, DeviceRegistry registry, EventBus bus, Clock clock) {
        this.access = access;
        this.registry = registry;
        this.bus = bus;
        this.clock = clock;
    }

    @Override
    public CompletableFuture<CommandResult> send(String mn, String cn, Map<String, String> params, Duration timeout) {
        if (access.sessions().get(mn) == null) {
            return CompletableFuture.failedFuture(new BizException(CommonError.DEVICE_OFFLINE));
        }
        long id = Ids.next();
        Hj212Request req = Hj212Request.of(mn, cn)
                .execTimeoutSeconds((int) Math.max(1, timeout.toSeconds()));
        if (params != null) {
            req.params(params);
        }
        CompletableFuture<Hj212CommandSender.Result> sent = access.commandSender().send(req);
        publish(mn, id, cn, null, "SENT");
        return sent.handle((r, e) -> {
            CommandResult result = e == null ? toResult(id, r) : failure(id, e);
            publish(mn, id, cn, result.qn(), result.status());
            return result;
        });
    }

    private static CommandResult toResult(long id, Hj212CommandSender.Result r) {
        String status;
        if (r.qnRtn != 1 && !r.notified) {
            status = "REJECTED";
        } else if (r.exeRtn == null) {
            status = "ACCEPTED";
        } else {
            status = r.exeRtn == 1 ? "SUCCESS" : "FAILED";
        }
        List<Map<String, String>> data = new ArrayList<>();
        synchronized (r.data) {
            for (Hj212Packet p : r.data) {
                data.add(flatten(p));
            }
        }
        return new CommandResult(id, r.qn, status, r.qnRtn, r.exeRtn, data);
    }

    private static CommandResult failure(long id, Throwable e) {
        Throwable cause = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
        if (cause instanceof TimeoutException) {
            return new CommandResult(id, null, "TIMEOUT", null, null, List.of());
        }
        if (cause instanceof IllegalStateException) {
            // 协议库：设备不在线、没有密钥不能下发 1014……
            throw new CompletionException(new BizException(CommonError.DEVICE_OFFLINE, cause.getMessage()));
        }
        throw cause instanceof RuntimeException re ? new CompletionException(re) : new CompletionException(cause);
    }

    /** 参数原样，因子字段写成 {@code w01018-Rtd}。 */
    static Map<String, String> flatten(Hj212Packet p) {
        Map<String, String> out = new LinkedHashMap<>(p.getParams());
        p.getFactors().forEach((code, fields) -> fields.forEach((k, v) -> out.put(code + "-" + k, v)));
        return out;
    }

    private void publish(String mn, long id, String cn, String qn, String status) {
        bus.publish(new HubEvent.CommandUpdated(registry.resolve(mn), id, cn, qn, status, clock.instant()));
    }
}
