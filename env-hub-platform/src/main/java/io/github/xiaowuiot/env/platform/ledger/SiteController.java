package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.audit.Audited;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "站点台账")
@RestController
@RequestMapping("/api/v1/sites")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class SiteController {

    private final SiteService service;

    @Operation(summary = "站点列表", description = "按关键字（名称、编号、地址、许可证号）、类型、组织过滤；电话脱敏")
    @PreAuthorize("hasAuthority('site:view')")
    @GetMapping
    public ApiResponse<PageResult<SiteService.SiteView>> page(SiteService.SiteQuery query, PageQuery page) {
        return ApiResponse.ok(service.page(query, page));
    }

    @Operation(summary = "站点详情", description = "带完整电话（编辑用）")
    @PreAuthorize("hasAuthority('site:view')")
    @GetMapping("/{id}")
    public ApiResponse<SiteService.SiteView> get(@PathVariable long id) {
        return ApiResponse.ok(service.get(id));
    }

    @Operation(summary = "新增站点")
    @PreAuthorize("hasAuthority('site:manage')")
    @Audited(module = "site", action = "新增站点", target = "#form.name()")
    @PostMapping
    public ApiResponse<Long> create(@Valid @RequestBody SiteService.SiteForm form) {
        return ApiResponse.ok(service.create(form));
    }

    @Operation(summary = "修改站点")
    @PreAuthorize("hasAuthority('site:manage')")
    @Audited(module = "site", action = "修改站点", target = "#id")
    @PutMapping("/{id}")
    public ApiResponse<Void> update(@PathVariable long id, @Valid @RequestBody SiteService.SiteForm form) {
        service.update(id, form);
        return ApiResponse.ok();
    }

    @Operation(summary = "删除站点", description = "站点下还有数采仪时不能删除")
    @PreAuthorize("hasAuthority('site:manage')")
    @Audited(module = "site", action = "删除站点", target = "#id")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        service.delete(id);
        return ApiResponse.ok();
    }

    @Operation(summary = "站点因子配置", description = "限值、小数位、连续超限次数、是否参与排放量")
    @PreAuthorize("hasAuthority('site:view')")
    @GetMapping("/{id}/factors")
    public ApiResponse<List<SiteService.SiteFactorView>> factors(@PathVariable long id) {
        return ApiResponse.ok(service.factors(id));
    }

    @Operation(summary = "保存站点因子配置", description = "整体替换")
    @PreAuthorize("hasAuthority('site:manage')")
    @Audited(module = "site", action = "修改站点因子配置", target = "#id")
    @PutMapping("/{id}/factors")
    public ApiResponse<Void> saveFactors(@PathVariable long id,
                                         @RequestBody List<SiteService.SiteFactorForm> factors) {
        service.saveFactors(id, factors == null ? List.of() : factors);
        return ApiResponse.ok();
    }
}
