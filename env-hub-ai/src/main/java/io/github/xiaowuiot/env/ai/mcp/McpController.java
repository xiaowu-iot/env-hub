package io.github.xiaowuiot.env.ai.mcp;

import io.github.xiaowuiot.env.ai.AiProperties;
import io.github.xiaowuiot.env.ai.agent.AiSecurity;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.core.i18n.Messages;
import io.swagger.v3.oas.annotations.Hidden;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.Optional;
import java.util.UUID;

/**
 * MCP 的 Streamable HTTP 传输（协议版本见 {@link McpServer#LATEST_VERSION}）：
 * <ul>
 *   <li>POST /mcp：客户端发一条 JSON-RPC 消息；请求返回 application/json 响应，通知 / 响应返回 202</li>
 *   <li>GET /mcp：本服务端不主动推消息，按规范返回 405</li>
 *   <li>DELETE /mcp：结束会话。服务端无状态（会话 ID 只是回显，不要求客户端带），直接返回 204</li>
 * </ul>
 * 平台的安全过滤链放行了 /mcp，认证在这里做：{@code Authorization: Bearer ehm_...}（后台创建的 MCP 访问密钥）。
 * 带 Origin 头的请求（浏览器）必须在白名单里，防 DNS 重绑定。
 */
@Slf4j
@Hidden
@RestController
@RequestMapping("/mcp")
@ConditionalOnHubRole(HubRole.PLATFORM)
@RequiredArgsConstructor
public class McpController {

    static final String SESSION_HEADER = "Mcp-Session-Id";
    static final String VERSION_HEADER = "MCP-Protocol-Version";

    private final McpServer server;
    private final McpKeyService keys;
    private final AiProperties props;
    private final JsonMapper json;

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<JsonNode> post(@RequestBody String body,
                                         @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
                                         @RequestHeader(value = HttpHeaders.ORIGIN, required = false) String origin,
                                         @RequestHeader(value = VERSION_HEADER, required = false) String version) {
        if (!props.isEnabled() || !props.getMcp().isEnabled()) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(server.error(null, McpServer.INTERNAL_ERROR, Messages.get("ai.mcp.disabled")));
        }
        if (origin != null && !props.getMcp().getAllowedOrigins().contains(origin)) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(server.error(null, McpServer.INVALID_REQUEST,
                    Messages.get("ai.mcp.originDenied")));
        }
        if (version != null && !McpServer.SUPPORTED_VERSIONS.contains(version)) {
            return ResponseEntity.badRequest().body(server.error(null, McpServer.INVALID_REQUEST,
                    Messages.get("ai.mcp.badVersion", version, String.valueOf(McpServer.SUPPORTED_VERSIONS))));
        }
        String token = authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)
                ? authorization.substring(7).strip() : null;
        McpKeyService.AuthResult auth = keys.check(token);
        if (auth.status() == McpKeyService.Status.INVALID) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer realm=\"env-hub-mcp\"")
                    .body(server.error(null, -32001, Messages.get("ai.mcp.keyInvalid")));
        }
        if (auth.status() == McpKeyService.Status.FORBIDDEN) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN)
                    .body(server.error(null, -32001, Messages.get("ai.mcp.creatorNoAiUse")));
        }
        JsonNode message;
        try {
            message = json.readTree(body);
        } catch (JacksonException e) {
            return ResponseEntity.badRequest().body(server.error(null, McpServer.PARSE_ERROR, Messages.get("ai.mcp.badJson")));
        }
        if (message != null && message.isArray()) {
            // 2025-06-18 起规范去掉了批量请求
            return ResponseEntity.badRequest().body(server.error(null, McpServer.INVALID_REQUEST, Messages.get("ai.mcp.noBatch")));
        }
        McpKeyService.McpPrincipal p = auth.principal();
        Optional<JsonNode> response = AiSecurity.runAs(p.authentication(), () -> server.handle(message, p));
        if (response.isEmpty()) {
            return ResponseEntity.accepted().build();
        }
        ResponseEntity.BodyBuilder ok = ResponseEntity.ok();
        if ("initialize".equals(message.path("method").asString(""))) {
            ok.header(SESSION_HEADER, UUID.randomUUID().toString());
            log.info("MCP 客户端接入：密钥 {}（{}），客户端 {}", p.keyName(), p.username(),
                    message.path("params").path("clientInfo").path("name").asString("未知"));
        }
        return ok.body(response.get());
    }

    @GetMapping
    public ResponseEntity<Void> stream() {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).header(HttpHeaders.ALLOW, "POST, DELETE").build();
    }

    @DeleteMapping
    public ResponseEntity<Void> end() {
        return ResponseEntity.noContent().build();
    }
}
