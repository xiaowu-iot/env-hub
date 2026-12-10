package io.github.xiaowuiot.env.platform.org;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.audit.Audited;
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

@Tag(name = "组织")
@RestController
@RequestMapping("/api/v1/orgs")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class OrganizationController {

    private final OrganizationService service;

    @Operation(summary = "组织树", description = "当前用户可见的部分（自己组织及下级）")
    @PreAuthorize("hasAuthority('org:view')")
    @GetMapping("/tree")
    public ApiResponse<List<OrganizationService.OrgNode>> tree() {
        return ApiResponse.ok(service.tree());
    }

    @Operation(summary = "新增组织")
    @PreAuthorize("hasAuthority('org:manage')")
    @Audited(module = "org", action = "新增组织", target = "#form.name()")
    @PostMapping
    public ApiResponse<Long> create(@Valid @RequestBody OrganizationService.OrgForm form) {
        return ApiResponse.ok(service.create(form).getId());
    }

    @Operation(summary = "修改组织", description = "改上级组织即移动，整棵子树跟着移动")
    @PreAuthorize("hasAuthority('org:manage')")
    @Audited(module = "org", action = "修改组织", target = "#id")
    @PutMapping("/{id}")
    public ApiResponse<Void> update(@PathVariable long id, @Valid @RequestBody OrganizationService.OrgForm form) {
        service.update(id, form);
        return ApiResponse.ok();
    }

    @Operation(summary = "删除组织", description = "有下级组织、用户、站点、数采仪时不能删除")
    @PreAuthorize("hasAuthority('org:manage')")
    @Audited(module = "org", action = "删除组织", target = "#id")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        service.delete(id);
        return ApiResponse.ok();
    }
}
