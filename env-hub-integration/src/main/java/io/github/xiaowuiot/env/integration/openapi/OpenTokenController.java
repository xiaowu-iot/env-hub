package io.github.xiaowuiot.env.integration.openapi;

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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "开放接口令牌")
@RestController
@RequestMapping("/api/v1/open-tokens")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class OpenTokenController {

    private final OpenTokenService service;

    @Operation(summary = "令牌列表", description = "只显示令牌前几位")
    @PreAuthorize("hasAuthority('openapi:manage')")
    @GetMapping
    public ApiResponse<PageResult<OpenTokenService.TokenView>> page(@RequestParam(required = false) String keyword,
                                                                    PageQuery page) {
        return ApiResponse.ok(service.page(keyword, page));
    }

    @Operation(summary = "创建令牌", description = "返回的 token 是明文，只返回这一次；库里只存哈希")
    @PreAuthorize("hasAuthority('openapi:manage')")
    @Audited(module = "openapi", action = "创建开放令牌", target = "#form.name()")
    @PostMapping
    public ApiResponse<OpenTokenService.CreatedToken> create(@Valid @RequestBody OpenTokenService.TokenForm form) {
        return ApiResponse.ok(service.create(form));
    }

    @Operation(summary = "修改令牌", description = "名称、组织、权限、过期时间、IP 白名单、限流、启停；令牌本身不变")
    @PreAuthorize("hasAuthority('openapi:manage')")
    @Audited(module = "openapi", action = "修改开放令牌", target = "#form.name()")
    @PutMapping("/{id}")
    public ApiResponse<Void> update(@PathVariable long id, @Valid @RequestBody OpenTokenService.TokenForm form) {
        service.update(id, form);
        return ApiResponse.ok();
    }

    @Operation(summary = "重新生成令牌", description = "旧令牌立即失效，新明文只返回这一次")
    @PreAuthorize("hasAuthority('openapi:manage')")
    @Audited(module = "openapi", action = "重新生成开放令牌", target = "#id")
    @PostMapping("/{id}/regenerate")
    public ApiResponse<OpenTokenService.CreatedToken> regenerate(@PathVariable long id) {
        return ApiResponse.ok(service.regenerate(id));
    }

    @Operation(summary = "删除令牌")
    @PreAuthorize("hasAuthority('openapi:manage')")
    @Audited(module = "openapi", action = "删除开放令牌", target = "#id")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        service.delete(id);
        return ApiResponse.ok();
    }
}
