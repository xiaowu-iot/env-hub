package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.common.ApiResponse;
import io.github.xiaowuiot.env.core.common.PageResult;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.device.FrameMonitor;
import io.github.xiaowuiot.env.platform.audit.Audited;
import io.github.xiaowuiot.env.platform.common.PageQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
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

/**
 * 数采仪台账、密钥、状态、报文监视。密码和密钥只写不读，接口只给指纹。
 */
@Tag(name = "数采仪台账")
@RestController
@RequestMapping("/api/v1/daus")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class DauController {

    private final DauService service;

    public record KeyForm(@NotBlank @Pattern(regexp = "^[0-9A-Za-z]{16}$", message = "{platform.validation.key}") String key) {

        @Override
        public String toString() {
            return "KeyForm[***]";
        }
    }

    @Operation(summary = "数采仪列表", description = "按关键字（MN、硬件序号、备注）、站点、版本、状态、在线过滤")
    @PreAuthorize("hasAuthority('dau:view')")
    @GetMapping
    public ApiResponse<PageResult<DauService.DauView>> page(DauService.DauQuery query, PageQuery page) {
        return ApiResponse.ok(service.page(query, page));
    }

    @Operation(summary = "数采仪详情")
    @PreAuthorize("hasAuthority('dau:view')")
    @GetMapping("/{id}")
    public ApiResponse<DauService.DauView> get(@PathVariable long id) {
        return ApiResponse.ok(service.get(id));
    }

    @Operation(summary = "登记数采仪", description = "可带访问密码、初始密钥（只写不读；带初始密钥要有 dau:key 权限）")
    @PreAuthorize("hasAuthority('dau:manage')")
    @Audited(module = "dau", action = "登记数采仪", target = "#form.mn()")
    @PostMapping
    public ApiResponse<Long> create(@Valid @RequestBody DauService.DauForm form) {
        return ApiResponse.ok(service.create(form));
    }

    @Operation(summary = "修改数采仪", description = "密码留空表示不改；改了 MN 会断开原 MN 的连接")
    @PreAuthorize("hasAuthority('dau:manage')")
    @Audited(module = "dau", action = "修改数采仪", target = "#id")
    @PutMapping("/{id}")
    public ApiResponse<Void> update(@PathVariable long id, @Valid @RequestBody DauService.DauForm form) {
        service.update(id, form);
        return ApiResponse.ok();
    }

    @Operation(summary = "删除数采仪", description = "下面还有监测设备时不能删除；在线连接一并断开")
    @PreAuthorize("hasAuthority('dau:manage')")
    @Audited(module = "dau", action = "删除数采仪", target = "#id")
    @DeleteMapping("/{id}")
    public ApiResponse<Void> delete(@PathVariable long id) {
        service.delete(id);
        return ApiResponse.ok();
    }

    @Operation(summary = "停用数采仪", description = "数据不再接收，在线连接断开")
    @PreAuthorize("hasAuthority('dau:manage')")
    @Audited(module = "dau", action = "停用数采仪", target = "#id")
    @PostMapping("/{id}/disable")
    public ApiResponse<Void> disable(@PathVariable long id) {
        service.setEnabled(id, false);
        return ApiResponse.ok();
    }

    @Operation(summary = "启用数采仪")
    @PreAuthorize("hasAuthority('dau:manage')")
    @Audited(module = "dau", action = "启用数采仪", target = "#id")
    @PostMapping("/{id}/enable")
    public ApiResponse<Void> enable(@PathVariable long id) {
        service.setEnabled(id, true);
        return ApiResponse.ok();
    }

    @Operation(summary = "密钥", description = "初始 / 当前 / 上一把的指纹和时间，不返回密钥")
    @PreAuthorize("hasAnyAuthority('dau:view', 'dau:key')")
    @GetMapping("/{id}/keys")
    public ApiResponse<List<DauService.KeyView>> keys(@PathVariable long id) {
        return ApiResponse.ok(service.keys(id));
    }

    @Operation(summary = "平台主动换钥", description = "生成新密钥，用当前密钥加密下发 1014 到这台数采仪当前的连接；返回命令记录 ID")
    @PreAuthorize("hasAuthority('dau:key')")
    @Audited(module = "dau", action = "换钥", target = "#id")
    @PostMapping("/{id}/keys/rotate")
    public ApiResponse<DauService.CommandRef> rotate(@PathVariable long id) {
        return ApiResponse.ok(service.rotateKey(id));
    }

    @Operation(summary = "重置为初始密钥", description = "附录 A.3.3：当前密钥换回初始密钥，上一把作废；不下发命令，commandId 为空")
    @PreAuthorize("hasAuthority('dau:key')")
    @Audited(module = "dau", action = "重置为初始密钥", target = "#id")
    @PostMapping("/{id}/keys/reset")
    public ApiResponse<DauService.CommandRef> reset(@PathVariable long id) {
        return ApiResponse.ok(service.resetKey(id));
    }

    @Operation(summary = "登记 / 更新初始密钥", description = "16 个字符（0~9、a~z、A~Z）；当前密钥没换过时一起换")
    @PreAuthorize("hasAuthority('dau:key')")
    @Audited(module = "dau", action = "登记初始密钥", target = "#id")
    @PutMapping("/{id}/keys/initial")
    public ApiResponse<Void> initialKey(@PathVariable long id, @Valid @RequestBody KeyForm form) {
        service.setInitialKey(id, form.key());
        return ApiResponse.ok();
    }

    /** 新访问密码：标准 NewPW 是 C6，1~6 位数字或字母。 */
    public record PasswordForm(@NotBlank @Pattern(regexp = "^[0-9A-Za-z]{1,6}$", message = "{platform.validation.newPw}")
                               String newPassword) {

        @Override
        public String toString() {
            return "PasswordForm[***]";
        }
    }

    @Operation(summary = "修改访问密码", description = "下发 1072，现场机回 9012 执行成功后才更新台账里的密码，失败不改；"
            + "返回命令记录 ID，结果按 ID 轮询；数采仪不在线 409")
    @PreAuthorize("hasAuthority('dau:manage')")
    @Audited(module = "dau", action = "修改访问密码", target = "#id")
    @PostMapping("/{id}/password")
    public ApiResponse<DauService.CommandRef> password(@PathVariable long id, @Valid @RequestBody PasswordForm form) {
        return ApiResponse.ok(service.changePassword(id, form.newPassword()));
    }

    @Operation(summary = "设备状态", description = "在线、最后时间、版本、加密、密钥到期、开机时间")
    @PreAuthorize("hasAuthority('dau:view')")
    @GetMapping("/{id}/state")
    public ApiResponse<DauService.StateView> state(@PathVariable long id) {
        return ApiResponse.ok(service.state(id));
    }

    @Operation(summary = "最近报文", description = "内存里每台最近 N 帧（eh.hj212.recent-frames），新的在前；加密报文给明文")
    @PreAuthorize("hasAuthority('raw:view')")
    @GetMapping("/{id}/frames")
    public ApiResponse<List<FrameMonitor.Frame>> frames(@PathVariable long id,
                                                       @RequestParam(defaultValue = "200") int limit) {
        return ApiResponse.ok(service.frames(id, limit));
    }
}
