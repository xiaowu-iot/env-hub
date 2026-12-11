package io.github.xiaowuiot.env.ai.model;

import java.util.function.Consumer;

/**
 * 逐行解析 Server-Sent Events：{@code event:} / {@code data:} 行累积，空行分发一个事件，{@code :} 开头是注释。
 * 多行 data 按规范用换行拼接。不是线程安全的，一个流一个实例。
 */
public final class SseParser {

    /**
     * @param event 事件名，没写 {@code event:} 时为空（OpenAI 兼容接口就是这样）
     */
    public record SseEvent(String event, String data) {
    }

    private final Consumer<SseEvent> sink;
    private String event;
    private StringBuilder data;

    public SseParser(Consumer<SseEvent> sink) {
        this.sink = sink;
    }

    public void line(String line) {
        if (line.isEmpty()) {
            dispatch();
            return;
        }
        if (line.charAt(0) == ':') {
            return;
        }
        int colon = line.indexOf(':');
        String field = colon < 0 ? line : line.substring(0, colon);
        String value = colon < 0 ? "" : line.substring(colon + 1);
        if (value.startsWith(" ")) {
            value = value.substring(1);
        }
        switch (field) {
            case "event" -> event = value;
            case "data" -> {
                if (data == null) {
                    data = new StringBuilder(value);
                } else {
                    data.append('\n').append(value);
                }
            }
            default -> {
                // id / retry 用不到
            }
        }
    }

    /** 流结束时调用：最后一个事件后面可能没有空行。 */
    public void finish() {
        dispatch();
    }

    private void dispatch() {
        if (data != null) {
            sink.accept(new SseEvent(event, data.toString()));
        }
        event = null;
        data = null;
    }
}
