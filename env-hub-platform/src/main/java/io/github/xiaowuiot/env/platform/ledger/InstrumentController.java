package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.PageResult;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "监测设备台账")
@RestController
@RequestMapping("/api/v1/instruments")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class InstrumentController {

    private final InstrumentService service;

    @Operation(summary = "监测设备列表", description = "按关键字（唯一标识、厂商、型号、因子）、数采仪、站点过滤；每页最多 2000 条")
    @PreAuthorize("hasAuthority('instrument:view')")
    @GetMapping
    public ApiResponse<PageResult<InstrumentService.InstrumentView>> page(InstrumentService.InstrumentQuery query,
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return ApiResponse.ok(service.page(query, page, size));
    }

    @Operation(summary = "新增监测设备", description = "唯一标识按表 6 校验：13 位数字 + 11 位产品序列号")
    @PreAuthorize("hasAuthority('instrument:manage')")
    @Audited(module = "instrument", action = "新增监测设备", target = "#form.sn()")
    @PostMapping
    public ApiResponse<Long> create(@Valid @RequestBody InstrumentService.InstrumentForm form) {
        return ApiResponse.ok(service.create(form));
    }

    @Operation(summary = "修改监测设备")
    @PreAuthorize("hasAuthority('instrument:manage')")
    @Audited(module = "instrument", action = "修改监测设备", target = "#id")
    @PutMapping("/{id}")
    public ApiResponse<Void> update(@PathVariable long id, @Valid @RequestBody InstrumentService.InstrumentForm form) {
        service.update(id, form);
        return ApiResponse.ok();
    }

    @Operation(summary = "删除监测设备")
    @PreAuthorize("hasAuthority('instrument:manage')")
    @Audited(module = "instrument", action = "删除监测设备", target = "#id")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        service.delete(id);
        return ApiResponse.ok();
    }
}
