package io.github.xiaowuiot.env.core.common;

import java.util.List;
import java.util.function.Function;

/**
 * 分页结果。页码从 1 开始。
 */
public record PageResult<T>(List<T> items, long total, int page, int size) {

    public PageResult {
        items = List.copyOf(items);
    }

    public static <T> PageResult<T> empty(int page, int size) {
        return new PageResult<>(List.of(), 0, page, size);
    }

    public <R> PageResult<R> map(Function<? super T, ? extends R> mapper) {
        return new PageResult<>(items.stream().<R>map(mapper).toList(), total, page, size);
    }

    public long pages() {
        return size <= 0 ? 0 : (total + size - 1) / size;
    }
}
