package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.platform.common.Specs;
import io.github.xiaowuiot.protocol.hj212.Hj212Factors;
import io.github.xiaowuiot.protocol.hj212.Hj212Packet;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 因子字典。启动时把协议库里两版附录 B 的全表（2017 / 2025）导入 {@code eh_factor}（builtin，只读，已有的不动），
 * 用户可以加自定义因子。
 */
@Slf4j
@Service
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class FactorService {

    /** 分类用协议库 {@link Hj212Factors.Category} 的枚举名 */
    public static final Set<String> CATEGORIES = java.util.Arrays.stream(Hj212Factors.Category.values())
            .map(Enum::name).collect(java.util.stream.Collectors.toUnmodifiableSet());
    public static final Set<String> STD_VERSIONS = Set.of("2017", "2025");
    /** 下拉框要一次拿某一版的全部因子（2025 版附录 B 约 600 个） */
    static final int MAX_PAGE_SIZE = 2000;

    private final FactorRepository factors;

    public record FactorQuery(String keyword, String category, String version) {
    }

    public record FactorForm(@NotBlank @Pattern(regexp = "^[0-9A-Za-z]{1,16}$", message = "{platform.validation.factorCode}") String code,
                             String category, @NotBlank @Size(max = 128) String nameZh, @Size(max = 128) String nameEn,
                             @Size(max = 32) String unit, @Size(max = 32) String couUnit,
                             @Size(max = 32) String dataType, Boolean enabled, String version) {
    }

    public record FactorView(String code, String category, String nameZh, String nameEn, String unit, String couUnit,
                             String dataType, String code2005, boolean builtin, boolean enabled, String version) {
    }

    // ---------------- 导入 ----------------

    @EventListener(ApplicationReadyEvent.class)
    public void importOnStartup() {
        try {
            int n = importBuiltin();
            if (n > 0) {
                log.info("因子字典：从协议库导入附录 B {} 条", n);
            }
        } catch (RuntimeException e) {
            log.warn("导入因子字典失败：{}", e.toString());
        }
    }

    /** 把两版附录 B 里库中还没有的编码导入，返回导入条数。 */
    @Transactional
    public int importBuiltin() {
        int count = 0;
        for (int version : new int[]{Hj212Packet.VERSION_2017, Hj212Packet.VERSION_2025}) {
            String v = version == Hj212Packet.VERSION_2025 ? "2025" : "2017";
            Set<String> existing = new HashSet<>();
            factors.findByStdVersion(v).forEach(f -> existing.add(f.getCode()));
            List<Factor> batch = new ArrayList<>();
            for (Hj212Factors.Factor f : Hj212Factors.all(version)) {
                // 表 B.10 里水、气两段重复出现的编码只留第一行
                if (!existing.add(f.code)) {
                    continue;
                }
                Factor e = new Factor();
                e.setStdVersion(v);
                e.setCode(f.code);
                e.setCategory(category(f.category));
                e.setNameZh(cut(f.name, 128));
                e.setNameEn(cut(blank(f.nameEn), 128));
                e.setUnit(cut(blank(f.unit), 32));
                e.setCouUnit(cut(blank(f.emissionUnit), 32));
                e.setDataType(cut(blank(f.dataType), 32));
                e.setCode2005(cut(blank(f.code2005), 16));
                e.setBuiltin(true);
                e.setEnabled(true);
                batch.add(e);
            }
            factors.saveAll(batch);
            count += batch.size();
        }
        return count;
    }

    static String category(Hj212Factors.Category c) {
        if (c == null) {
            return "OTHER";
        }
        return c.name();
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static String cut(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

    // ---------------- 查询、自定义 ----------------

    /** 分页；每页最多 {@value #MAX_PAGE_SIZE} 条（下拉框一次取一版的全部）。版本不填时查 2025 版。 */
    @Transactional(readOnly = true)
    public PageResult<FactorView> page(FactorQuery q, Integer page, Integer size) {
        int s = size == null || size < 1 ? 20 : Math.min(size, MAX_PAGE_SIZE);
        int p = page == null || page < 1 ? 1 : Math.min(page, Integer.MAX_VALUE / s);
        String version = q.version() == null || q.version().isBlank() ? "2025" : q.version().trim();
        Specification<Factor> spec = Specs.<Factor>eq("stdVersion", version)
                .and(Specs.keyword(q.keyword(), "code", "nameZh", "nameEn"))
                .and(Specs.eq("category", LedgerSupport.upper(q.category())));
        Page<Factor> result = factors.findAll(spec, PageRequest.of(p - 1, s, Sort.by("builtin").descending()
                .and(Sort.by("id"))));
        return new PageResult<>(result.getContent().stream().map(FactorService::view).toList(),
                result.getTotalElements(), p, s);
    }

    static FactorView view(Factor f) {
        return new FactorView(f.getCode(), f.getCategory(), f.getNameZh(), f.getNameEn(), f.getUnit(), f.getCouUnit(),
                f.getDataType(), f.getCode2005(), f.isBuiltin(), f.isEnabled(), f.getStdVersion());
    }

    @Transactional
    public void create(FactorForm form) {
        String version = version(form.version());
        String code = form.code().trim();
        if (factors.findByStdVersionAndCode(version, code).isPresent()) {
            throw BizException.i18n(CommonError.CONFLICT, "platform.factor.exists", code);
        }
        Factor f = new Factor();
        f.setStdVersion(version);
        f.setCode(code);
        f.setBuiltin(false);
        apply(f, form);
        factors.save(f);
    }

    @Transactional
    public void update(String code, FactorForm form) {
        String version = version(form.version());
        Factor f = factors.findByStdVersionAndCode(version, code.trim())
                .orElseThrow(() -> BizException.notFound(Messages.get("platform.entity.factor")));
        if (f.isBuiltin()) {
            throw BizException.i18n(CommonError.CONFLICT, "platform.factor.builtin", code);
        }
        apply(f, form);
    }

    private static void apply(Factor f, FactorForm form) {
        String category = LedgerSupport.upper(form.category());
        category = category == null ? "OTHER" : category;
        if (!CATEGORIES.contains(category)) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.factor.categoryInvalid", form.category());
        }
        f.setCategory(category);
        f.setNameZh(form.nameZh().trim());
        f.setNameEn(LedgerSupport.trim(form.nameEn()));
        f.setUnit(LedgerSupport.trim(form.unit()));
        f.setCouUnit(LedgerSupport.trim(form.couUnit()));
        f.setDataType(LedgerSupport.trim(form.dataType()));
        f.setEnabled(form.enabled() == null || form.enabled());
    }

    private static String version(String v) {
        String s = v == null || v.isBlank() ? "2025" : v.trim().toUpperCase(Locale.ROOT);
        if (!STD_VERSIONS.contains(s)) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.factor.versionInvalid", v);
        }
        return s;
    }
}
