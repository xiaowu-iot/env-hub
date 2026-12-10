package io.github.xiaowuiot.env.platform.setting;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.audit.Audited;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

@Tag(name = "系统设置")
@RestController
@RequestMapping("/api/v1/settings")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class SettingController {

    private final SettingService settings;

    public record SettingItem(String key, String label, String value, boolean publicRead) {
    }

    @Operation(summary = "全部设置", description = "含说明和当前值（未改过的显示默认值）；有专门设置页的项不在这里")
    @PreAuthorize("hasAuthority('setting:manage')")
    @GetMapping
    public ApiResponse<List<SettingItem>> list() {
        return ApiResponse.ok(Arrays.stream(SettingKey.values()).filter(SettingKey::listed)
                .map(k -> new SettingItem(k.code(), k.label(), settings.get(k), k.publicRead()))
                .toList());
    }

    @Operation(summary = "前端公共设置", description = "地图瓦片源、默认中心等，任何登录用户可读")
    @GetMapping("/public")
    public ApiResponse<Map<String, String>> publicSettings() {
        return ApiResponse.ok(settings.all(true));
    }

    @Operation(summary = "修改设置", description = "键值对，值为空表示恢复默认")
    @PreAuthorize("hasAuthority('setting:manage')")
    @Audited(module = "setting", action = "修改系统设置", target = "#changes.keySet()")
    @PutMapping
    public ApiResponse<Void> update(@RequestBody Map<String, String> changes) {
        settings.update(changes);
        return ApiResponse.ok();
    }
}
