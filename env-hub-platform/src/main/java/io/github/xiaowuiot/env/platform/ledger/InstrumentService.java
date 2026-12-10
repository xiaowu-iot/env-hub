package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.common.DataScope;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.github.xiaowuiot.env.platform.common.Specs;
import jakarta.persistence.criteria.Predicate;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 自动监测设备（分析仪）台账，挂在数采仪下。设备唯一标识按表 6 校验结构：厂商识别代码 + 产品类别代码 + 校验位
 * 共 13 位数字（EAN-13），再加 11 位产品序列号，共 24 个字符。
 */
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class InstrumentService {

    /** 表 6：13 位数字（EAN-13，未取得编码的由上位机赋码，不校验校验位）+ 11 位产品序列号 */
    static final Pattern SN = Pattern.compile("\\d{13}[0-9A-Za-z]{11}");

    private final InstrumentRepository instruments;
    private final DauRepository daus;
    private final SiteRepository sites;
    private final DauService dauService;
    private final SiteService siteService;
    private final LedgerSupport support;

    public record InstrumentQuery(String keyword, Long dauId, Long siteId) {
    }

    public record InstrumentForm(@NotNull Long dauId, @NotBlank @Size(max = 24) String sn,
                                 @Size(max = 16) String factorCode, @Size(max = 64) String vendor,
                                 @Size(max = 64) String model,
                                 @Digits(integer = 12, fraction = 6) BigDecimal rangeUpper,
                                 @Digits(integer = 12, fraction = 6) BigDecimal rangeLower,
                                 Instant installedAt) {
    }

    public record InstrumentView(long id, long dauId, String mn, Long siteId, String siteName, String sn,
                                 String factorCode, String factorName, String vendor, String model,
                                 BigDecimal rangeUpper, BigDecimal rangeLower, Instant installedAt) {
    }

    /** 分页，每页最多 2000 条（下拉框一次取全部）。 */
    @Transactional(readOnly = true)
    public PageResult<InstrumentView> page(InstrumentQuery q, Integer page, Integer size) {
        int s = size == null || size < 1 ? 20 : Math.min(size, 2000);
        int p = page == null || page < 1 ? 1 : Math.min(page, Integer.MAX_VALUE / s);
        Specification<Instrument> spec = scope(dauScope(q.siteId()))
                .and(Specs.keyword(q.keyword(), "sn", "vendor", "model", "factorCode"))
                .and(Specs.eq("dauId", q.dauId()));
        PageResult<Instrument> result = PageQuery.result(instruments.findAll(spec,
                PageRequest.of(p - 1, s, Sort.by(Sort.Direction.DESC, "id"))), i -> i);
        return new PageResult<>(views(result.items()), result.total(), result.page(), result.size());
    }

    /** 数据范围（按数采仪所在站点的组织）和站点筛选合在一起：数采仪 ID 的子查询。 */
    private record DauFilter(DataScope scope, Long siteId) {
    }

    private DauFilter dauScope(Long siteId) {
        return new DauFilter(support.scope(), siteId);
    }

    private static Specification<Instrument> scope(DauFilter f) {
        if (f.scope().unrestricted() && f.siteId() == null) {
            return Specification.unrestricted();
        }
        return (root, q, cb) -> {
            if (!f.scope().unrestricted() && f.scope().orgIds().isEmpty()) {
                return cb.disjunction();
            }
            Subquery<Long> dq = q.subquery(Long.class);
            Root<Dau> d = dq.from(Dau.class);
            Subquery<Long> sq = q.subquery(Long.class);
            Root<Site> s = sq.from(Site.class);
            sq.select(s.get("id"));
            List<Predicate> conditions = new ArrayList<>();
            if (!f.scope().unrestricted()) {
                conditions.add(s.get("orgId").in(f.scope().orgIds()));
            }
            if (f.siteId() != null) {
                conditions.add(cb.equal(s.get("id"), f.siteId()));
            }
            sq.where(conditions.toArray(Predicate[]::new));
            dq.select(d.get("id")).where(d.get("siteId").in(sq));
            return root.get("dauId").in(dq);
        };
    }

    private List<InstrumentView> views(List<Instrument> list) {
        if (list.isEmpty()) {
            return List.of();
        }
        Map<Long, Dau> dauMap = new HashMap<>();
        daus.findAllById(list.stream().map(Instrument::getDauId).collect(Collectors.toSet()))
                .forEach(d -> dauMap.put(d.getId(), d));
        Map<Long, String> siteNames = new HashMap<>();
        sites.findAllById(dauMap.values().stream().map(Dau::getSiteId).filter(Objects::nonNull)
                .collect(Collectors.toSet())).forEach(s -> siteNames.put(s.getId(), s.getName()));
        Set<String> codes = list.stream().map(Instrument::getFactorCode).filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<String, String> names = siteService.factorNames(codes);
        return list.stream().map(i -> {
            Dau d = dauMap.get(i.getDauId());
            Long siteId = d == null ? null : d.getSiteId();
            return new InstrumentView(i.getId(), i.getDauId(), d == null ? null : d.getMn(), siteId,
                    siteNames.get(siteId), i.getSn(), i.getFactorCode(), names.get(i.getFactorCode()), i.getVendor(),
                    i.getModel(), i.getRangeUpper(), i.getRangeLower(), i.getInstalledAt());
        }).toList();
    }

    @Transactional
    public long create(InstrumentForm form) {
        Instrument i = new Instrument();
        apply(i, form);
        if (instruments.existsBySn(i.getSn())) {
            throw BizException.i18n(CommonError.CONFLICT, "platform.instrument.snExists", i.getSn());
        }
        return instruments.save(i).getId();
    }

    @Transactional
    public void update(long id, InstrumentForm form) {
        Instrument i = load(id);
        String oldSn = i.getSn();
        apply(i, form);
        if (!oldSn.equals(i.getSn()) && instruments.existsBySn(i.getSn())) {
            throw BizException.i18n(CommonError.CONFLICT, "platform.instrument.snExists", i.getSn());
        }
    }

    @Transactional
    public void delete(long id) {
        instruments.delete(load(id));
    }

    private Instrument load(long id) {
        Instrument i = instruments.findById(id)
                .orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.instrument")));
        dauService.load(i.getDauId());
        return i;
    }

    private void apply(Instrument i, InstrumentForm form) {
        dauService.load(form.dauId());
        String sn = form.sn().trim();
        if (!SN.matcher(sn).matches()) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.instrument.snInvalid", sn);
        }
        if (form.rangeUpper() != null && form.rangeLower() != null
                && form.rangeLower().compareTo(form.rangeUpper()) > 0) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.instrument.rangeInvalid");
        }
        i.setDauId(form.dauId());
        i.setSn(sn);
        i.setFactorCode(LedgerSupport.trim(form.factorCode()));
        i.setVendor(LedgerSupport.trim(form.vendor()));
        i.setModel(LedgerSupport.trim(form.model()));
        i.setRangeUpper(form.rangeUpper());
        i.setRangeLower(form.rangeLower());
        i.setInstalledAt(form.installedAt());
    }
}
