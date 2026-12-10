package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.BizException;
import io.github.xiaowuiot.env.core.common.CommonError;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.audit.Audited;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 因子字典：两版附录 B（内置只读）加自定义因子。
 */
@Tag(name = "因子字典")
@RestController
@RequestMapping("/api/v1/factors")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class FactorController {

    private final FactorService service;

    @Operation(summary = "因子列表", description = "按关键字（编码、名称）、分类、版本（2017 / 2025，默认 2025）过滤；每页最多 2000 条")
    @PreAuthorize("hasAuthority('factor:view')")
    @GetMapping
    public ApiResponse<PageResult<FactorService.FactorView>> page(FactorService.FactorQuery query,
                                                                  @RequestParam(required = false) Integer page,
                                                                  @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(service.page(query, page, size));
    }

    @Operation(summary = "新增自定义因子")
    @PreAuthorize("hasAuthority('factor:manage')")
    @Audited(module = "factor", action = "新增自定义因子", target = "#form.code()")
    @PostMapping
    public ApiResponse<Void> create(@Valid @RequestBody FactorService.FactorForm form) {
        service.create(form);
        return ApiResponse.ok();
    }

    @Operation(summary = "修改自定义因子", description = "内置因子只读；版本在请求体里（默认 2025）")
    @PreAuthorize("hasAuthority('factor:manage')")
    @Audited(module = "factor", action = "修改自定义因子", target = "#form.code()")
    @PutMapping({"", "/{code}"})
    public ApiResponse<Void> update(@PathVariable(required = false) String code,
                                    @Valid @RequestBody FactorService.FactorForm form) {
        if (code != null && !code.equals(form.code())) {
            throw BizException.i18n(CommonError.BAD_REQUEST, "platform.factor.codeImmutable");
        }
        service.update(form.code(), form);
        return ApiResponse.ok();
    }
}
