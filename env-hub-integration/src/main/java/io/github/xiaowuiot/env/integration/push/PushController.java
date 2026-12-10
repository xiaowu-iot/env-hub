package io.github.xiaowuiot.env.integration.push;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.List;

/**
 * 数据推送中心。目前只有数据类型目录；目标、订阅、投递记录的接口随推送调度一起加入。
 */
@Tag(name = "数据推送")
@RestController
@RequestMapping("/api/v1/push")
@ConditionalOnHubRole(HubRole.INTEGRATION)
public class PushController {

    public record DataTypeView(String code, String label) {
    }

    @Operation(summary = "可订阅的数据类型")
    @PreAuthorize("hasAnyAuthority('push:view', 'push:manage')")
    @GetMapping("/data-types")
    public ApiResponse<List<DataTypeView>> dataTypes() {
        return ApiResponse.ok(Arrays.stream(PushDataType.values())
                .map(t -> new DataTypeView(t.code(), t.label())).toList());
    }
}
