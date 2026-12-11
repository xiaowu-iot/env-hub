package io.github.xiaowuiot.env.platform.alarm;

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

import java.util.List;

@Tag(name = "报警规则")
@RestController
@RequestMapping("/api/v1/alarm-rules")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class RuleController {

    private final RuleService service;

    @Operation(summary = "规则类型", description = "每种类型的名称和参数表单定义（key、label、type：NUMBER / SELECT / BOOL / "
            + "PERIOD、min、max、options、defaultValue、hint），前端按定义渲染；报警类型编码和规则类型相同")
    @PreAuthorize("hasAnyAuthority('alarm-rule:manage', 'alarm:view', 'notify:view')")
    @GetMapping("/types")
    public ApiResponse<List<RuleType.TypeView>> types() {
        return ApiResponse.ok(RuleType.views());
    }

    @Operation(summary = "规则列表", description = "内置的在前；type、enabled、keyword（名称）筛选")
    @PreAuthorize("hasAuthority('alarm-rule:manage')")
    @GetMapping
    public ApiResponse<PageResult<RuleService.RuleView>> page(@RequestParam(required = false) String type,
                                                              @RequestParam(required = false) Boolean enabled,
                                                              @RequestParam(required = false) String keyword,
                                                              PageQuery page) {
        return ApiResponse.ok(service.page(type, enabled, keyword, page));
    }

    @Operation(summary = "规则详情")
    @PreAuthorize("hasAuthority('alarm-rule:manage')")
    @GetMapping("/{id}")
    public ApiResponse<RuleService.RuleView> get(@PathVariable long id) {
        return ApiResponse.ok(service.get(id));
    }

    @Operation(summary = "新增规则", description = """
            例：{"name":"COD 小时均值超标","type":"OVER_LIMIT","scope":"SITE","scopeIds":[1],
            "params":{"period":"HOUR","consecutive":1},"level":3}。保存即生效，不用重启。""")
    @PreAuthorize("hasAuthority('alarm-rule:manage')")
    @Audited(module = "alarm", action = "新增报警规则", target = "#form.name()")
    @PostMapping
    public ApiResponse<Long> create(@Valid @RequestBody RuleService.RuleForm form) {
        return ApiResponse.ok(service.create(form));
    }

    @Operation(summary = "修改规则", description = "内置规则不能改类型")
    @PreAuthorize("hasAuthority('alarm-rule:manage')")
    @Audited(module = "alarm", action = "修改报警规则", target = "#form.name()")
    @PutMapping("/{id}")
    public ApiResponse<Void> update(@PathVariable long id, @Valid @RequestBody RuleService.RuleForm form) {
        service.update(id, form);
        return ApiResponse.ok();
    }

    @Operation(summary = "删除规则", description = "内置规则不能删除（可以停用）；规则产生的报警保留，需要手动关闭")
    @PreAuthorize("hasAuthority('alarm-rule:manage')")
    @Audited(module = "alarm", action = "删除报警规则", target = "#id")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        service.delete(id);
        return ApiResponse.ok();
    }
}
