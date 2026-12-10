package io.github.xiaowuiot.env.platform.notify;

import io.github.xiaowuiot.env.core.i18n.Messages;
import io.github.xiaowuiot.env.core.config.ConditionalOnHubRole;
import io.github.xiaowuiot.env.core.config.HubRole;
import io.github.xiaowuiot.env.platform.PlatformProperties;
import io.github.xiaowuiot.env.platform.common.OutboundAddressPolicy;
import io.github.xiaowuiot.env.platform.common.PlatformError;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.env.Environment;
import org.springframework.mail.MailException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;

/**
 * 按渠道把通知发出去（同步调用，由调用方放在虚拟线程里）。每种渠道一个分支，对 sealed 配置穷举 switch。
 * 失败抛 {@link SendException}，带上对方返回的错误信息，记进发送记录。
 */
@Slf4j
@Component
@ConditionalOnHubRole(HubRole.PLATFORM)
public class ChannelDispatcher {

    private static final int MAX_ERROR = 200;

    public static final class SendException extends RuntimeException {
        public SendException(String message) {
            super(message, null, false, false);
        }
    }

    private final JsonMapper json;
    private final ObjectProvider<JavaMailSender> mail;
    private final Environment env;
    private final PlatformProperties props;
    private final Clock clock;
    private final HttpClient http;
    private final OutboundAddressPolicy outbound;

    public ChannelDispatcher(JsonMapper json, ObjectProvider<JavaMailSender> mail, Environment env,
                             PlatformProperties props, Clock clock) {
        this.json = json;
        this.mail = mail;
        this.env = env;
        this.props = props;
        this.clock = clock;
        this.outbound = new OutboundAddressPolicy(props.getNotify().getOutbound());
        this.http = HttpClient.newBuilder()
                .connectTimeout(props.getNotify().getHttpTimeout())
                .followRedirects(HttpClient.Redirect.NEVER)
                .executor(Executors.newVirtualThreadPerTaskExecutor())
                .build();
    }

    /** 保存渠道时先查一遍地址，配置错了当场提示，而不是等报警来了才发现发不出去。 */
    public void checkTarget(ChannelConfig config) {
        String url = config.targetUrl();
        if (url != null) {
            outbound.check(url, PlatformError.NOTIFY_CHANNEL_INVALID);
        }
    }

    public void send(ChannelConfig config, NotifyMessage msg) {
        switch (config) {
            case ChannelConfig.DingTalk d -> dingTalk(d, msg);
            case ChannelConfig.WeCom w -> weCom(w, msg);
            case ChannelConfig.Feishu f -> feishu(f, msg);
            case ChannelConfig.Email e -> email(e, msg);
            case ChannelConfig.Webhook w -> webhook(w, msg);
        }
    }

    /** 钉钉加签：timestamp + "\n" + secret 用 secret 做 HMAC-SHA256，Base64 后 URL 编码，拼在地址上。 */
    private void dingTalk(ChannelConfig.DingTalk d, NotifyMessage msg) {
        String url = d.webhook();
        if (d.secret() != null && !d.secret().isBlank()) {
            long ts = clock.millis();
            String sign = Base64.getEncoder().encodeToString(hmac(d.secret(), ts + "\n" + d.secret()));
            url += (url.contains("?") ? "&" : "?") + "timestamp=" + ts + "&sign="
                    + URLEncoder.encode(sign, StandardCharsets.UTF_8);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("msgtype", "markdown");
        body.put("markdown", Map.of("title", msg.title(), "text", "### " + msg.title() + "\n\n"
                + msg.content().replace("\n", "\n\n") + mentions(d.atMobiles())));
        body.put("at", Map.of("atMobiles", d.atMobiles(), "isAtAll", d.atAll()));
        expectCode(post(url, json.writeValueAsString(body), Map.of()), "errcode", "errmsg");
    }

    private static String mentions(List<String> mobiles) {
        return mobiles.isEmpty() ? "" : "\n\n" + String.join(" ", mobiles.stream().map(m -> "@" + m).toList());
    }

    private void weCom(ChannelConfig.WeCom w, NotifyMessage msg) {
        Map<String, Object> text = new LinkedHashMap<>();
        text.put("content", msg.title() + "\n" + msg.content());
        text.put("mentioned_mobile_list", w.mentionedMobiles());
        expectCode(post(w.webhook(), json.writeValueAsString(Map.of("msgtype", "text", "text", text)), Map.of()),
                "errcode", "errmsg");
    }

    /** 飞书签名：以 timestamp + "\n" + secret 为密钥、对空串做 HMAC-SHA256，Base64；时间戳是秒，放在请求体里。 */
    private void feishu(ChannelConfig.Feishu f, NotifyMessage msg) {
        Map<String, Object> body = new LinkedHashMap<>();
        if (f.secret() != null && !f.secret().isBlank()) {
            long ts = clock.millis() / 1000;
            body.put("timestamp", String.valueOf(ts));
            body.put("sign", Base64.getEncoder().encodeToString(hmac(ts + "\n" + f.secret(), "")));
        }
        body.put("msg_type", "text");
        body.put("content", Map.of("text", msg.title() + "\n" + msg.content()));
        String resp = post(f.webhook(), json.writeValueAsString(body), Map.of());
        JsonNode node = parse(resp);
        // 新版返回 code，旧版返回 StatusCode
        JsonNode code = node.has("code") ? node.get("code") : node.get("StatusCode");
        if (code != null && code.asInt() != 0) {
            throw new SendException(Messages.get("platform.notify.feishuReturned", code.asInt(), text(node, "msg")));
        }
    }

    private void email(ChannelConfig.Email e, NotifyMessage msg) {
        JavaMailSender sender = mail.getIfAvailable();
        if (sender == null) {
            throw new SendException(Messages.get("platform.notify.mailNotConfigured"));
        }
        SimpleMailMessage m = new SimpleMailMessage();
        String from = props.getNotify().getMailFrom() != null ? props.getNotify().getMailFrom()
                : env.getProperty("spring.mail.username");
        if (from != null) {
            m.setFrom(from);
        }
        m.setTo(e.recipients().toArray(String[]::new));
        m.setSubject(msg.title());
        m.setText(msg.content());
        try {
            sender.send(m);
        } catch (MailException ex) {
            throw new SendException(Messages.get("platform.notify.mailFailed", truncate(ex.getMostSpecificCause().getMessage())));
        }
    }

    private void webhook(ChannelConfig.Webhook w, NotifyMessage msg) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("event", msg.event());
        body.put("title", msg.title());
        body.put("content", msg.content());
        body.put("alarm", msg.alarm());
        String payload = json.writeValueAsString(body);
        Map<String, String> headers = new LinkedHashMap<>(w.headers());
        if (w.secret() != null && !w.secret().isBlank()) {
            String ts = String.valueOf(clock.millis());
            headers.put("X-VH-Timestamp", ts);
            headers.put("X-VH-Signature", HexFormat.of().formatHex(hmac(w.secret(), ts + "." + payload)));
        }
        post(w.url(), payload, headers);
    }

    private String post(String url, String body, Map<String, String> headers) {
        // 每次发送前都查：DNS 解析结果会变，保存时查过不代表现在还指向公网
        outbound.violation(url).ifPresent(problem -> {
            throw new SendException(problem);
        });
        HttpRequest.Builder req = HttpRequest.newBuilder(URI.create(url))
                .timeout(props.getNotify().getHttpTimeout())
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        headers.forEach(req::header);
        try {
            HttpResponse<String> resp = http.send(req.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() / 100 != 2) {
                throw new SendException(Messages.get("platform.notify.httpStatus", resp.statusCode(), truncate(resp.body())));
            }
            return resp.body();
        } catch (IOException e) {
            throw new SendException(Messages.get("platform.notify.requestFailed", e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : " " + truncate(e.getMessage()))));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SendException(Messages.get("platform.notify.interrupted"));
        } catch (IllegalArgumentException e) {
            throw new SendException(Messages.get("platform.notify.badUrlOrHeaders"));
        }
    }

    private void expectCode(String resp, String codeField, String messageField) {
        JsonNode node = parse(resp);
        if (node.has(codeField) && node.get(codeField).asInt() != 0) {
            throw new SendException(Messages.get("platform.notify.returnedError", node.get(codeField).asInt(), text(node, messageField)));
        }
    }

    private JsonNode parse(String resp) {
        try {
            return resp == null || resp.isBlank() ? json.createObjectNode() : json.readTree(resp);
        } catch (RuntimeException e) {
            return json.createObjectNode();
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode v = node.get(field);
        return v == null ? "" : truncate(v.asString());
    }

    static byte[] hmac(String key, String data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(data.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 不可用", e);
        }
    }

    private static String truncate(String s) {
        return s == null || s.length() <= MAX_ERROR ? s : s.substring(0, MAX_ERROR) + "…";
    }
}
