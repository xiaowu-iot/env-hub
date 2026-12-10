package io.github.xiaowuiot.env.access.codec;

import io.github.xiaowuiot.env.access.registry.DeviceRegistry;
import io.github.xiaowuiot.env.core.config.ProtocolZone;
import io.github.xiaowuiot.env.core.device.DeviceRef;
import io.github.xiaowuiot.env.core.event.EventBus;
import io.github.xiaowuiot.env.core.event.EventType;
import io.github.xiaowuiot.env.core.event.HubEvent;
import io.github.xiaowuiot.protocol.codec.session.Session;
import io.github.xiaowuiot.protocol.hj212.Hj212Commands;
import io.github.xiaowuiot.protocol.hj212.Hj212Format;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import io.github.xiaowuiot.protocol.hj212.server.Hj212Server;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BiConsumer;

/**
 * 协议库交上来的报文 → 总线事件（详细设计 2.1）。应答（9013 / 9014）由协议库按 Flag 的应答位回，这里只发事件，
 * 返回的 future 立即完成。
 * <ul>
 *   <li>2011 → DATA_RTD；2051 / 2061 / 2031 → DATA_STAT（平台提取回来的标 fetched）</li>
 *   <li>2013、2021、2041、2052、2062、2081、2111 和其他 2xxx → DATA_OTHER</li>
 *   <li>3015、3019、3020 → SITE_INFO；1014 → KEY_EVENT（REQUESTED）</li>
 *   <li>有订阅者时（报文监视、抓包）再发一份 RAW_FRAME：按解析结果重新组帧，2025 加密报文给的是明文</li>
 * </ul>
 */
public final class UplinkPublisher implements Hj212Server.Listener {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");
    private static final Set<String> SITE_INFO = Set.of(Hj212Commands.OVER_LIMIT_SAMPLE, Hj212Commands.GET_SN,
            Hj212Commands.GET_INFO);

    private final EventBus bus;
    private final DeviceRegistry registry;
    private final ProtocolZone zone;
    private final Clock clock;
    private final Counter upMessages;
    private volatile BiConsumer<Session, Hj212Packet> keyRequestHandler = (s, p) -> {
    };

    public UplinkPublisher(EventBus bus, DeviceRegistry registry, ProtocolZone zone, Clock clock, MeterRegistry meters) {
        this.bus = bus;
        this.registry = registry;
        this.zone = zone;
        this.clock = clock;
        this.upMessages = meters == null ? null
                : Counter.builder("eh.access.messages").tag("direction", "up").register(meters);
    }

    /** 现场机请求换钥（1014）时调用，带上请求来自的会话（连接），自动换钥在这里接上。 */
    public void onKeyRequest(BiConsumer<Session, Hj212Packet> handler) {
        this.keyRequestHandler = handler;
    }

    @Override
    public CompletionStage<Void> onPacket(Session session, Hj212Packet p) {
        if (upMessages != null) {
            upMessages.increment();
        }
        Instant now = clock.instant();
        String version = Versions.name(p.version());
        registry.detected(p.getMn(), version);
        DeviceRef device = registry.resolve(p.getMn());
        if (bus.hasSubscribers(EventType.RAW_FRAME)) {
            bus.publish(new HubEvent.RawFrame(device, session.getChannel().id().asShortText(),
                    HubEvent.Direction.UP, Hj212Format.frame(Hj212Format.format(p)), true, p.isEncrypted(), now));
        }
        HubEvent event = toEvent(device, version, p, now);
        if (event != null) {
            bus.publish(event);
        }
        if (Hj212Commands.SECRET_KEY.equals(p.getCn())) {
            keyRequestHandler.accept(session, p);
        }
        return CompletableFuture.completedFuture(null);
    }

    HubEvent toEvent(DeviceRef device, String version, Hj212Packet p, Instant now) {
        String cn = p.getCn();
        Instant dataTime = dataTime(p.getParam("DataTime"), now);
        return switch (cn) {
            case Hj212Commands.REALTIME -> new HubEvent.RtdReported(device, version, dataTime, p.isRefill(),
                    p.getFactors(), now);
            case Hj212Commands.MINUTE -> stat(device, version, p, HubEvent.Period.MINUTE, dataTime, now);
            case Hj212Commands.HOUR -> stat(device, version, p, HubEvent.Period.HOUR, dataTime, now);
            case Hj212Commands.DAY -> stat(device, version, p, HubEvent.Period.DAY, dataTime, now);
            case Hj212Commands.SECRET_KEY -> new HubEvent.KeyEvent(device, HubEvent.KeyAction.REQUESTED,
                    p.getParam("SKCreateTime"), null, now);
            default -> {
                if (SITE_INFO.contains(cn)) {
                    yield new HubEvent.SiteInfoReported(device, version, cn, dataTime, p.getFactors(), now);
                }
                if (cn.length() == 4 && cn.charAt(0) == '2') {
                    yield new HubEvent.OtherDataReported(device, version, cn, dataTime, p.isRefill(), p.getFactors(),
                            now);
                }
                yield null;
            }
        };
    }

    private static HubEvent stat(DeviceRef device, String version, Hj212Packet p, HubEvent.Period period,
                                 Instant dataTime, Instant now) {
        return new HubEvent.StatReported(device, version, p.getCn(), period, dataTime, p.isRefill(), p.isRequested(),
                null, p.getFactors(), now);
    }

    /** DataTime 按协议时区（北京时间）解析，没有或格式不对时用收到的时间。 */
    private Instant dataTime(String s, Instant fallback) {
        if (s == null || s.length() < 14) {
            return fallback;
        }
        try {
            return LocalDateTime.parse(s.substring(0, 14), TIME).atZone(zone.zone()).toInstant();
        } catch (DateTimeParseException e) {
            return fallback;
        }
    }
}
