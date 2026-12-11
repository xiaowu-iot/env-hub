package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.command.CommandGateway;
import io.github.xiaowuiot.env.core.command.CommandGateway.ActivationCandidate;
import io.github.xiaowuiot.env.core.common.Addresses;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.common.Ids;
import io.github.xiaowuiot.env.core.crypto.SecretField;
import io.github.xiaowuiot.env.core.crypto.SecretFields;
import io.github.xiaowuiot.env.core.device.FrameMasks;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.security.SecurityContexts;
import io.github.xiaowuiot.env.platform.setting.SettingKey;
import io.github.xiaowuiot.env.platform.setting.SettingService;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 待激活（2025 联网激活）和未登记的数采仪：列表、赋码、登记、忽略。记录由接入节点写进 {@code eh_pending_device}。
 */
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class PendingService {

    private final PendingDeviceRepository pending;
    private final DauRepository daus;
    private final LedgerSupport support;
    private final SecretFields secrets;
    private final ObjectProvider<CommandGateway> gateway;
    private final SettingService settings;
    private final DauStatusLog statusLog;

    /**
     * @param conflict    同一个硬件序号同时出现在几条连接上（可能被冒用）
     * @param online      发 1001 的连接还连着（断开的不能赋码）
     * @param connections 现在发着这个硬件序号的连接（冲突时有多条），给管理员核对远端地址
     */
    public record ActivationView(long id, String hwSn, String cpuid, String mac, String protocolVersion,
                                 String remoteAddr, String connectionId, Instant firstSeen, Instant lastSeen,
                                 long frameCount, boolean conflict, boolean online, String status,
                                 List<ConnectionView> connections) {
    }

    /**
     * @param lastSeen 这条连接最近一次发 1001 的时间
     */
    public record ConnectionView(String remoteAddr, String connectionId, Instant lastSeen) {
    }

    /**
     * @param mn        入网编码，空时按硬件指纹生成（24 位 0~9、A~F）
     * @param checklist 附录 F 核对清单里勾了的项（只记审计，不校验）
     */
    public record ApproveForm(@NotNull Long siteId, @Pattern(regexp = "^$|^[0-9A-Fa-f]{24}$", message = "{platform.validation.mn2025}") String mn,
                              @Size(max = 32) String password, String encryptMode,
                              @Pattern(regexp = LedgerSupport.KEY_REGEX, message = "{platform.validation.key}") String initialKey,
                              Boolean reactivate, List<String> checklist) {

        @Override
        public String toString() {
            return "ApproveForm[siteId=" + siteId + ", mn=" + mn + ", reactivate=" + reactivate + "]";
        }
    }

    public record PendingView(long id, String mn, String remoteAddr, String policy, Instant firstSeen,
                              Instant lastSeen, long frameCount, String lastFrame, String status) {
    }

    public record RegisterForm(Long siteId, @Size(max = 32) String password, String encryptMode,
                               String protocolVersion) {

        @Override
        public String toString() {
            return "RegisterForm[siteId=" + siteId + "]";
        }
    }

    // ---------------- 待激活 ----------------

    @Transactional(readOnly = true)
    public List<ActivationView> activations() {
        if (!activationAllowed()) {
            return List.of();
        }
        Map<String, List<ConnectionView>> byHw = new HashMap<>();
        for (ActivationCandidate c : live()) {
            if (c.hardwareSn() != null) {
                byHw.computeIfAbsent(c.hardwareSn(), k -> new ArrayList<>()).add(new ConnectionView(
                        Addresses.normalize(c.remoteAddress()), c.connectionId(), c.receivedAt()));
            }
        }
        return pending.findTop1000ByKindAndStatusOrderByLastSeenDesc(PendingDevice.ACTIVATION, "NEW").stream()
                .map(p -> {
                    List<ConnectionView> conns = byHw.getOrDefault(p.getHwSn(), List.of()).stream()
                            .sorted(Comparator.comparing(ConnectionView::lastSeen,
                                    Comparator.nullsLast(Comparator.reverseOrder())))
                            .toList();
                    long n = conns.stream().map(ConnectionView::connectionId).distinct().count();
                    return new ActivationView(p.getId(), p.getHwSn(), p.getCpuid(), p.getMac(), p.getProtocolVer(),
                            Addresses.normalize(p.getRemoteAddr()), p.getConnectionId(), p.getFirstSeen(),
                            p.getLastSeen(), p.getFrameCount(), n > 1, n > 0, p.getStatus(), conns);
                }).toList();
    }

    /**
     * 联网激活能不能由当前用户处理：系统设置「联网激活只由不受限用户处理」（默认开）时只有不受限的用户可以。
     * 待激活设备还没有组织，受限用户看到的是全平台的硬件信息，还能把别的组织的设备忽略掉或抢先赋码
     */
    private boolean activationAllowed() {
        return support.scope().unrestricted()
                || !Boolean.parseBoolean(settings.get(SettingKey.ACTIVATION_UNRESTRICTED_ONLY));
    }

    private void checkActivationAllowed() {
        if (!activationAllowed()) {
            throw new BizException(CommonError.FORBIDDEN, Messages.get("platform.activation.unrestrictedOnly"));
        }
    }

    private List<ActivationCandidate> live() {
        CommandGateway g = gateway.getIfAvailable();
        return g == null ? List.of() : g.pendingActivations();
    }

    /** 赋码：校验站点、生成入网编码，交给接入层登记并下发 1002，返回命令记录 ID。 */
    public DauService.CommandRef approve(long id, ApproveForm form) {
        checkActivationAllowed();
        // 和台账登记、修改一致：写初始密钥要 dau:key；重新激活会覆盖已登记数采仪的访问密码和加密要求，要 dau:manage
        if (LedgerSupport.trim(form.initialKey()) != null) {
            support.requirePermission("dau:key");
        }
        if (Boolean.TRUE.equals(form.reactivate())) {
            support.requirePermission("dau:manage");
        }
        PendingDevice p = load(id, PendingDevice.ACTIVATION);
        support.site(form.siteId());
        String mn = form.mn() == null || form.mn().isBlank() ? generateMn(p) : form.mn().trim().toUpperCase(Locale.ROOT);
        // 重新激活会覆盖已登记的数采仪（站点、密码、加密要求）：已登记的 MN 也要在当前用户的数据范围内；
        // 范围外的说"MN 不可用"，不暴露它属于别的组织
        daus.findByMn(mn).ifPresent(existing -> {
            if (!support.visible(existing)) {
                throw support.mnTaken(existing, mn);
            }
        });
        CommandGateway g = gateway.getIfAvailable();
        if (g == null) {
            throw new BizException(CommonError.UNAVAILABLE);
        }
        String encrypt = LedgerSupport.encryptMode(form.encryptMode(), null);
        CommandGateway.Submitted s = g.activate(new CommandGateway.ActivationOrder(p.getHwSn(), null, mn,
                LedgerSupport.trim(form.password()), encrypt, LedgerSupport.trim(form.initialKey()), form.siteId(),
                Boolean.TRUE.equals(form.reactivate())),
                new CommandGateway.Origin(CommandGateway.Source.WEB, SecurityContexts.operatorName()));
        return new DauService.CommandRef(s.commandId());
    }

    /**
     * 按硬件指纹（i23005、CPUID、MAC）生成 24 位入网编码（6.3.3：0~9、A~F）。同一台设备重新激活得到同一个编码；
     * 已经被别的设备占用时换一个。
     */
    String generateMn(PendingDevice p) {
        String seed = String.join("|", nz(p.getHwSn()), nz(p.getCpuid()), nz(p.getMac()));
        for (int i = 0; i < 100; i++) {
            String mn = sha256(i == 0 ? seed : seed + "#" + i).substring(0, 24);
            var existing = daus.findByMn(mn);
            if (existing.isEmpty() || p.getHwSn() != null && p.getHwSn().equals(existing.get().getHwSn())) {
                return mn;
            }
        }
        throw new BizException(CommonError.CONFLICT);
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static String sha256(String s) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().withUpperCase().formatHex(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Transactional
    public void ignoreActivation(long id) {
        checkActivationAllowed();
        load(id, PendingDevice.ACTIVATION).setStatus("IGNORED");
    }

    // ---------------- 未登记 ----------------

    @Transactional(readOnly = true)
    public List<PendingView> unknown() {
        if (!support.scope().unrestricted()) {
            // 未登记设备没有组织，只有不受限的用户能看
            return List.of();
        }
        // 最近一帧里的访问密码：有 dau:key 的给原文（登记时可以照抄），其他打码
        boolean plain = support.canSeePassword();
        return pending.findTop1000ByKindAndStatusOrderByLastSeenDesc(PendingDevice.UNKNOWN, "NEW").stream()
                .map(p -> new PendingView(p.getId(), p.getMn(), Addresses.normalize(p.getRemoteAddr()), p.getPolicy(),
                        p.getFirstSeen(), p.getLastSeen(), p.getFrameCount(),
                        plain ? p.getLastFrame() : FrameMasks.maskPassword(p.getLastFrame()), p.getStatus()))
                .toList();
    }

    /** 把未登记的数采仪登记进台账，返回数采仪 ID。 */
    @Transactional
    public long register(long id, RegisterForm form) {
        PendingDevice p = load(id, PendingDevice.UNKNOWN);
        if (p.getMn() == null || daus.existsByMn(p.getMn())) {
            throw BizException.i18n(CommonError.CONFLICT, "platform.dau.mnExists", p.getMn());
        }
        if (form.siteId() != null) {
            support.site(form.siteId());
        }
        String version = LedgerSupport.version(form.protocolVersion());
        String encrypt = LedgerSupport.encryptMode(form.encryptMode(), "NONE");
        if ("REQUIRED".equals(encrypt)) {
            // 必须加密要先有密钥：先按可选登记，登记初始密钥后再改成必须
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.dau.keyRequired");
        }
        Dau d = new Dau();
        d.setId(Ids.next());
        d.setMn(p.getMn());
        d.setSiteId(form.siteId());
        d.setProtocolVersion(version);
        d.setEncryptMode(encrypt);
        d.setStatus("ACTIVE");
        d.setUnknownFactorPolicy("KEEP");
        String pw = LedgerSupport.trim(form.password());
        if (pw != null) {
            d.setPasswordEnc(secrets.seal(SecretField.DAU_PASSWORD, d.getId(), pw));
        }
        long dauId = daus.save(d).getId();
        statusLog.record(dauId, DauStatusLog.REGISTER, d.getStatus());
        p.setStatus("REGISTERED");
        support.invalidateAfterCommit(p.getMn());
        return dauId;
    }

    @Transactional
    public void ignoreUnknown(long id) {
        load(id, PendingDevice.UNKNOWN).setStatus("IGNORED");
    }

    private PendingDevice load(long id, String kind) {
        PendingDevice p = pending.findById(id).filter(x -> kind.equals(x.getKind()))
                .orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.pending")));
        if (!support.scope().unrestricted() && PendingDevice.UNKNOWN.equals(kind)) {
            throw new BizException(CommonError.FORBIDDEN, Messages.get("platform.scope.noDevice"));
        }
        return p;
    }
}
