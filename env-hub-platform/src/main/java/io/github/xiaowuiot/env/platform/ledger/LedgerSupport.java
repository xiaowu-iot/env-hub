package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.device.DeviceDirectory;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.security.AccessGuard;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.security.DataScopeResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 台账几个服务共用的：数据权限（站点按组织，数采仪按所在站点的组织，没挂站点的只有不受限的用户能看）、
 * 改完通知接入层丢缓存、常用校验。
 */
@RequiredArgsConstructor
public class LedgerSupport {

    /** 密钥和 NewSK 一样是 C16：16 个字符，0~9、a~z、A~Z。 */
    public static final Pattern KEY = Pattern.compile("[0-9A-Za-z]{16}");
    public static final String KEY_REGEX = "^$|^[0-9A-Za-z]{16}$";
    public static final Set<String> ENCRYPT_MODES = Set.of("NONE", "OPTIONAL", "REQUIRED");
    public static final Set<String> VERSIONS = Set.of("AUTO", "2005", "2017", "2025");

    private final SiteRepository sites;
    private final DataScopeResolver scopes;
    private final DeviceDirectory directory;
    private final AccessGuard guard;

    public DataScope scope() {
        return scopes.current();
    }

    /**
     * 当前用户能不能看报文里的访问密码原文：有密钥管理权限（dau:key）的能看，其他的接口返回时打码
     * （{@link io.github.xiaowuiot.env.core.device.FrameMasks}；库里、内存里保留原文，排查密码错误用）。
     */
    public boolean canSeePassword() {
        return guard.hasPermission("dau:key");
    }

    /** 当前用户没有这个权限点时抛 403。 */
    public void requirePermission(String permission) {
        if (!guard.hasPermission(permission)) {
            throw new BizException(CommonError.FORBIDDEN);
        }
    }

    /** 站点存在、当前用户能看。 */
    public Site site(long id) {
        Site s = sites.findById(id).orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.site")));
        if (!scopes.current().allows(s.getOrgId())) {
            throw new BizException(CommonError.FORBIDDEN, Messages.get("platform.scope.noSite"));
        }
        return s;
    }

    /** 数采仪当前用户能不能看：按所在站点的组织；没挂站点的只有不受限的用户能看。 */
    public void checkDau(Dau d) {
        if (!visible(d)) {
            throw new BizException(CommonError.FORBIDDEN, Messages.get("platform.scope.noDevice"));
        }
    }

    /** 同 {@link #checkDau}，不抛异常。 */
    public boolean visible(Dau d) {
        DataScope scope = scopes.current();
        if (scope.unrestricted()) {
            return true;
        }
        Long orgId = d.getSiteId() == null ? null : sites.findById(d.getSiteId()).map(Site::getOrgId).orElse(null);
        return scope.allows(orgId);
    }

    /**
     * MN 已被别的数采仪占用时的报错：占用的那台当前用户看得到，说"已登记"（409）；看不到的统一说"MN 不可用"（400，
     * 和格式不对一样），不让受限用户借此试探别的组织有哪些 MN。
     */
    public BizException mnTaken(Dau existing, String mn) {
        return visible(existing) ? BizException.i18n(CommonError.CONFLICT, "platform.dau.mnExists", mn)
                : BizException.i18n(CommonError.BAD_REQUEST, "platform.dau.mnUnavailable", mn);
    }

    /** 受限用户登记、修改数采仪时必须挂到自己范围内的站点：不挂站点的话建完自己就看不到、删不掉，还占着这个 MN。 */
    public void requireSiteIfRestricted(Long siteId) {
        if (siteId == null && !scopes.current().unrestricted()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.dau.siteRequired");
        }
    }

    /** 事务提交后让接入层丢掉这个 MN 的缓存（档案、密钥、抓包任务）。 */
    public void invalidateAfterCommit(String mn) {
        if (mn == null || mn.isEmpty()) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    directory.invalidate(mn);
                }
            });
        } else {
            directory.invalidate(mn);
        }
    }

    /**
     * 管理员在台账里改了访问密码或密钥：事务提交后让接入层以台账为准（丢掉它还没写进库的、现场机改出来的新密码 / 新密钥），
     * 再丢缓存。
     */
    public void overrideSecretsAfterCommit(String mn) {
        if (mn == null || mn.isEmpty()) {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    directory.secretsOverridden(mn);
                }
            });
        } else {
            directory.secretsOverridden(mn);
        }
    }

    public static String upper(String s) {
        return s == null || s.isBlank() ? null : s.trim().toUpperCase(Locale.ROOT);
    }

    public static String trim(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /** 加密要求：空时按默认值，非法值报 400。 */
    public static String encryptMode(String s, String defaultValue) {
        String v = upper(s);
        if (v == null) {
            return defaultValue;
        }
        if (!ENCRYPT_MODES.contains(v)) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.dau.encryptInvalid", s);
        }
        return v;
    }

    public static String version(String s) {
        String v = upper(s);
        if (v == null) {
            return "AUTO";
        }
        if (!VERSIONS.contains(v)) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.dau.versionInvalid", s);
        }
        return v;
    }

    /** 电话脱敏：保留前 3 位和后 4 位。 */
    public static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return null;
        }
        String p = phone.trim();
        if (p.length() <= 7) {
            return p.charAt(0) + "*".repeat(p.length() - 1);
        }
        return p.substring(0, 3) + "*".repeat(p.length() - 7) + p.substring(p.length() - 4);
    }
}
