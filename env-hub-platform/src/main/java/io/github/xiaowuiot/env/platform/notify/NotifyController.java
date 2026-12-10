package io.github.xiaowuiot.env.platform.notify;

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

@Tag(name = "通知")
@RestController
@RequestMapping("/api/v1/notify")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class NotifyController {

    private final NotifyConfigService service;

    @Operation(summary = "通知渠道列表", description = "配置里的机器人令牌、加签密钥已打码；修改时原样传回打码值表示不改")
    @PreAuthorize("hasAnyAuthority('notify:view', 'notify:manage')")
    @GetMapping("/channels")
    public ApiResponse<List<NotifyConfigService.ChannelView>> channels() {
        return ApiResponse.ok(service.channels());
    }

    @Operation(summary = "新增通知渠道", description = """
            config.type：DINGTALK {webhook, secret, atMobiles, atAll}；WECOM {webhook, mentionedMobiles}；
            FEISHU {webhook, secret}；EMAIL {recipients}（SMTP 用 spring.mail.* 配置）；WEBHOOK {url, secret, headers}""")
    @PreAuthorize("hasAuthority('notify:manage')")
    @Audited(module = "notify", action = "新增通知渠道", target = "#form.name()")
    @PostMapping("/channels")
    public ApiResponse<Long> createChannel(@Valid @RequestBody NotifyConfigService.ChannelForm form) {
        return ApiResponse.ok(service.createChannel(form));
    }

    @Operation(summary = "修改通知渠道")
    @PreAuthorize("hasAuthority('notify:manage')")
    @Audited(module = "notify", action = "修改通知渠道", target = "#form.name()")
    @PutMapping("/channels/{id}")
    public ApiResponse<Void> updateChannel(@PathVariable long id,
                                           @Valid @RequestBody NotifyConfigService.ChannelForm form) {
        service.updateChannel(id, form);
        return ApiResponse.ok();
    }

    @Operation(summary = "删除通知渠道", description = "被策略使用时不能删除")
    @PreAuthorize("hasAuthority('notify:manage')")
    @Audited(module = "notify", action = "删除通知渠道", target = "#id")
    @DeleteMapping("/channels/{id}")
    public ApiResponse<Void> deleteChannel(@PathVariable long id) {
        service.deleteChannel(id);
        return ApiResponse.ok();
    }

    @Operation(summary = "测试发送", description = "同步发一条测试消息（含重试），返回结果")
    @PreAuthorize("hasAuthority('notify:manage')")
    @Audited(module = "notify", action = "测试通知渠道", target = "#id")
    @PostMapping("/channels/{id}/test")
    public ApiResponse<NotifyConfigService.TestResult> test(@PathVariable long id) {
        return ApiResponse.ok(service.test(id));
    }

    @Operation(summary = "通知策略列表")
    @PreAuthorize("hasAnyAuthority('notify:view', 'notify:manage')")
    @GetMapping("/policies")
    public ApiResponse<List<NotifyConfigService.PolicyView>> policies() {
        return ApiResponse.ok(service.policies());
    }

    @Operation(summary = "新增通知策略", description = "模板占位符：{siteName} {mn} {factor} {type} {typeName} {level} {levelName} {value} {limit} {time} {endTime} {detail} {event} {status}")
    @PreAuthorize("hasAuthority('notify:manage')")
    @Audited(module = "notify", action = "新增通知策略", target = "#form.name()")
    @PostMapping("/policies")
    public ApiResponse<Long> createPolicy(@Valid @RequestBody NotifyConfigService.PolicyForm form) {
        return ApiResponse.ok(service.createPolicy(form));
    }

    @Operation(summary = "修改通知策略")
    @PreAuthorize("hasAuthority('notify:manage')")
    @Audited(module = "notify", action = "修改通知策略", target = "#form.name()")
    @PutMapping("/policies/{id}")
    public ApiResponse<Void> updatePolicy(@PathVariable long id,
                                          @Valid @RequestBody NotifyConfigService.PolicyForm form) {
        service.updatePolicy(id, form);
        return ApiResponse.ok();
    }

    @Operation(summary = "删除通知策略")
    @PreAuthorize("hasAuthority('notify:manage')")
    @Audited(module = "notify", action = "删除通知策略", target = "#id")
    @DeleteMapping("/policies/{id}")
    public ApiResponse<Void> deletePolicy(@PathVariable long id) {
        service.deletePolicy(id);
        return ApiResponse.ok();
    }

    @Operation(summary = "发送记录")
    @PreAuthorize("hasAuthority('notify:view')")
    @GetMapping("/records")
    public ApiResponse<PageResult<NotifyConfigService.RecordView>> records(NotifyConfigService.RecordQuery query,
                                                                           PageQuery page) {
        return ApiResponse.ok(service.records(query, page));
    }
}
