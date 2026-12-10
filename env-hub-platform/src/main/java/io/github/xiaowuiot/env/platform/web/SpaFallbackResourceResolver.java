package io.github.xiaowuiot.env.platform.web;

import org.springframework.core.io.Resource;
import org.springframework.web.servlet.resource.PathResourceResolver;

import java.io.IOException;
import java.util.List;

/**
 * 单页应用回退：静态资源找不到、又不是接口路径、也不像文件时，返回 {@code index.html}，
 * 让前端路由处理 {@code /realtime}、{@code /sites/123} 这类地址（刷新页面不会 404）。
 */
public final class SpaFallbackResourceResolver extends PathResourceResolver {

    /** 这些前缀属于后端，找不到就是 404，不能回退到页面。 */
    static final List<String> RESERVED = List.of("api/", "open/", "ws/", "mcp", "actuator", "v3/",
            "swagger-ui", "error");

    @Override
    protected Resource getResource(String resourcePath, Resource location) throws IOException {
        Resource resource = super.getResource(resourcePath, location);
        if (resource != null || !isSpaRoute(resourcePath)) {
            return resource;
        }
        Resource index = location.createRelative("index.html");
        return index.exists() && index.isReadable() ? index : null;
    }

    /** 前端路由：不是后端前缀，最后一段不带扩展名（带扩展名的是缺失的静态文件）。 */
    public static boolean isSpaRoute(String path) {
        String p = path.startsWith("/") ? path.substring(1) : path;
        if (RESERVED.stream().anyMatch(p::startsWith)) {
            return false;
        }
        String last = p.substring(p.lastIndexOf('/') + 1);
        return !last.contains(".");
    }
}
