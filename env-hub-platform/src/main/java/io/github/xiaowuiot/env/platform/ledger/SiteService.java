package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.security.AccessGuard;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.common.Forms;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.common.PlatformError;
import io.github.xiaowuiot.env.platform.common.Specs;
import io.github.xiaowuiot.env.platform.org.DefaultOrg;
import io.github.xiaowuiot.env.platform.org.Organization;
import io.github.xiaowuiot.env.platform.org.OrganizationRepository;
import jakarta.validation.Validator;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 站点台账和站点因子配置。非超级管理员只能看、管自己组织及下级的站点。
 */
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class SiteService {

    /** 一个站点最多配置多少个因子（附录 B 一版约 600 个，整体替换一次的请求体不能无限大） */
    static final int MAX_SITE_FACTORS = 1000;
    public static final Set<String> SITE_TYPES = Set.of("WASTEWATER", "WASTEGAS", "AIR", "WATER", "NOISE", "DUST",
            "OTHER");

    private final SiteRepository sites;
    private final SiteFactorRepository siteFactors;
    private final DauRepository daus;
    private final FactorRepository factors;
    private final OrganizationRepository orgs;
    private final LedgerSupport support;
    private final Validator validator;
    private final AccessGuard guard;

    public record SiteQuery(String keyword, String siteType, Long orgId) {
    }

    public record SiteForm(@NotNull Long orgId, @NotBlank @Size(max = 64) String name, @Size(max = 64) String code,
                           @NotBlank String siteType, @Pattern(regexp = "^$|^\\d{2}$") String st,
                           @DecimalMin("-180") @DecimalMax("180") BigDecimal lng,
                           @DecimalMin("-90") @DecimalMax("90") BigDecimal lat,
                           @Size(max = 255) String address, @Size(max = 32) String contact,
                           @Size(max = 32) String phone, @Size(max = 64) String permitNo,
                           @Size(max = 255) String outletQr, @Size(max = 255) String remark) {
    }

    /**
     * @param phone       完整电话，只在详情接口里给（要有 site:manage 权限），列表为空
     * @param phoneMasked 脱敏后的电话
     * @param online      任一数采仪在线
     */
    public record SiteView(long id, long orgId, String orgName, String name, String code, String siteType, String st,
                           BigDecimal lng, BigDecimal lat, String address, String contact, String phone,
                           String phoneMasked, String permitNo, String outletQr, String remark, long dauCount,
                           boolean online) {
    }

    public record SiteFactorForm(@NotBlank @Size(max = 16) String factorCode, @Size(max = 32) String unit,
                                 @Min(0) @Max(6) Integer decimals,
                                 @Digits(integer = 12, fraction = 6) BigDecimal upperLimit,
                                 @Digits(integer = 12, fraction = 6) BigDecimal lowerLimit,
                                 @Pattern(regexp = "^$|^(RAW|ZS)$") String limitType,
                                 @Min(1) @Max(1000) Integer consecutiveN, Boolean emission, Boolean enabled) {
    }

    public record SiteFactorView(String factorCode, String factorName, String unit, Integer decimals,
                                 BigDecimal upperLimit, BigDecimal lowerLimit, String limitType, int consecutiveN,
                                 boolean emission, boolean enabled) {
    }

    @Transactional(readOnly = true)
    public PageResult<SiteView> page(SiteQuery q, PageQuery page) {
        DataScope scope = support.scope();
        Specification<Site> spec = scope.<Site>spec("orgId")
                .and(Specs.keyword(q.keyword(), "name", "code", "address", "permitNo"))
                .and(Specs.eq("siteType", LedgerSupport.upper(q.siteType())))
                .and(Specs.eq("orgId", q.orgId()));
        PageResult<Site> result = PageQuery.result(sites.findAll(spec, page.pageable()), s -> s);
        return new PageResult<>(views(result.items(), false), result.total(), result.page(), result.size());
    }

    @Transactional(readOnly = true)
    public SiteView get(long id) {
        return views(List.of(support.site(id)), true).get(0);
    }

    private List<SiteView> views(List<Site> list, boolean detail) {
        if (list.isEmpty()) {
            return List.of();
        }
        Set<Long> ids = list.stream().map(Site::getId).collect(Collectors.toSet());
        Map<Long, long[]> counts = new HashMap<>();
        for (Object[] row : daus.countBySites(ids)) {
            counts.put((Long) row[0], new long[]{((Number) row[1]).longValue(),
                    row[2] == null ? 0 : ((Number) row[2]).longValue()});
        }
        Map<Long, String> orgNames = orgNames(list.stream().map(Site::getOrgId).collect(Collectors.toSet()));
        List<SiteView> out = new ArrayList<>(list.size());
        for (Site s : list) {
            long[] c = counts.getOrDefault(s.getId(), new long[]{0, 0});
            out.add(new SiteView(s.getId(), s.getOrgId(), orgNames.get(s.getOrgId()), s.getName(), s.getCode(),
                    s.getSiteType(), s.getSt(), s.getLng(), s.getLat(), s.getAddress(), s.getContact(),
                    detail && guard.hasPermission("site:manage") ? s.getPhone() : null,
                    LedgerSupport.maskPhone(s.getPhone()), s.getPermitNo(),
                    s.getOutletQr(), s.getRemark(), c[0], c[1] > 0));
        }
        return out;
    }

    private Map<Long, String> orgNames(Collection<Long> ids) {
        Map<Long, String> out = new HashMap<>();
        for (Organization o : orgs.findAllById(ids)) {
            out.put(o.getId(), DefaultOrg.displayName(o.getId(), o.getName()));
        }
        return out;
    }

    @Transactional
    public long create(SiteForm form) {
        Site s = new Site();
        apply(s, form);
        return sites.save(s).getId();
    }

    @Transactional
    public void update(long id, SiteForm form) {
        Site s = support.site(id);
        Long oldOrg = s.getOrgId();
        apply(s, form);
        if (!java.util.Objects.equals(oldOrg, s.getOrgId())) {
            // 换了组织：站点下数采仪的目录缓存（按 MN 做权限检查用）里还是旧组织，提交后让它们失效
            daus.findBySiteId(id).forEach(d -> support.invalidateAfterCommit(d.getMn()));
        }
    }

    @Transactional
    public void delete(long id) {
        Site s = support.site(id);
        if (daus.existsBySiteId(id)) {
            throw BizException.i18n(PlatformError.IN_USE, "platform.site.hasDau");
        }
        siteFactors.deleteBySiteId(id);
        sites.delete(s);
    }

    private void apply(Site s, SiteForm form) {
        String type = LedgerSupport.upper(form.siteType());
        if (!SITE_TYPES.contains(type)) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.site.typeInvalid", form.siteType());
        }
        if (orgs.findById(form.orgId()).isEmpty()) {
            throw BizException.notFound(Messages.get("platform.entity.org"));
        }
        if (!support.scope().allows(form.orgId())) {
            throw new BizException(CommonError.FORBIDDEN, Messages.get("platform.scope.noOrg"));
        }
        s.setOrgId(form.orgId());
        s.setName(form.name().trim());
        s.setCode(LedgerSupport.trim(form.code()));
        s.setSiteType(type);
        s.setSt(LedgerSupport.trim(form.st()));
        s.setLng(form.lng());
        s.setLat(form.lat());
        s.setAddress(LedgerSupport.trim(form.address()));
        s.setContact(LedgerSupport.trim(form.contact()));
        if (form.phone() != null) {
            // 列表只给脱敏后的电话：编辑时不传（null）表示不改，传空串表示清空
            s.setPhone(LedgerSupport.trim(form.phone()));
        }
        s.setPermitNo(LedgerSupport.trim(form.permitNo()));
        s.setOutletQr(LedgerSupport.trim(form.outletQr()));
        s.setRemark(LedgerSupport.trim(form.remark()));
    }

    // ---------------- 站点因子 ----------------

    @Transactional(readOnly = true)
    public List<SiteFactorView> factors(long siteId) {
        support.site(siteId);
        List<SiteFactor> list = siteFactors.findBySiteIdOrderByFactorCode(siteId);
        Map<String, String> names = factorNames(list.stream().map(SiteFactor::getFactorCode).toList());
        return list.stream().map(f -> new SiteFactorView(f.getFactorCode(), names.get(f.getFactorCode()), f.getUnit(),
                f.getDecimals(), f.getUpperLimit(), f.getLowerLimit(), f.getLimitType(), f.getConsecutiveN(),
                f.isEmission(), f.isEnabled())).toList();
    }

    /** 整体替换站点的因子配置。 */
    @Transactional
    public void saveFactors(long siteId, List<SiteFactorForm> forms) {
        support.site(siteId);
        if (forms.size() > MAX_SITE_FACTORS) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.site.factorTooMany",
                    String.valueOf(MAX_SITE_FACTORS));
        }
        Set<String> codes = new HashSet<>();
        for (SiteFactorForm f : forms) {
            if (f == null) {
                throw new BizException(CommonError.BAD_REQUEST);
            }
            Forms.validate(validator, f);
            if (!codes.add(f.factorCode().trim())) {
                throw BizException.i18n(CommonError.BAD_REQUEST, "platform.site.factorDuplicate", f.factorCode());
            }
            if (f.upperLimit() != null && f.lowerLimit() != null && f.lowerLimit().compareTo(f.upperLimit()) > 0) {
                throw BizException.i18n(CommonError.BAD_REQUEST, "platform.site.limitRange", f.factorCode());
            }
        }
        siteFactors.deleteBySiteId(siteId);
        siteFactors.flush();
        for (SiteFactorForm f : forms) {
            SiteFactor e = new SiteFactor();
            e.setSiteId(siteId);
            e.setFactorCode(f.factorCode().trim());
            e.setUnit(LedgerSupport.trim(f.unit()));
            e.setDecimals(f.decimals());
            e.setUpperLimit(f.upperLimit());
            e.setLowerLimit(f.lowerLimit());
            e.setLimitType(f.limitType() == null || f.limitType().isBlank() ? "RAW" : f.limitType());
            e.setConsecutiveN(f.consecutiveN() == null ? 1 : f.consecutiveN());
            e.setEmission(Boolean.TRUE.equals(f.emission()));
            e.setEnabled(f.enabled() == null || f.enabled());
            siteFactors.save(e);
        }
    }

    /** 因子名称：优先 2025 版，没有再用 2017 版和自定义的。 */
    Map<String, String> factorNames(Collection<String> codes) {
        Map<String, String> out = new HashMap<>();
        if (codes.isEmpty()) {
            return out;
        }
        boolean en = !Messages.isChinese();
        for (Factor f : factors.findByCodeIn(codes)) {
            String name = en && f.getNameEn() != null && !f.getNameEn().isBlank() ? f.getNameEn() : f.getNameZh();
            if ("2025".equals(f.getStdVersion()) || !out.containsKey(f.getCode())) {
                out.put(f.getCode(), name);
            }
        }
        return out;
    }
}
