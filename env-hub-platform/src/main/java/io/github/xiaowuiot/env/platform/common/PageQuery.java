package io.github.xiaowuiot.env.platform.common;

import io.github.xiaowuiot.env.core.common.PageResult;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.util.List;
import java.util.function.Function;

/**
 * 分页参数，页码从 1 开始。每页最多 500 条，防止一次拉全表。
 * 页码有上限，保证偏移量不超过 int（JPA 的 setFirstResult、内存分页的 subList 都是 int），超大页码返回空页而不是溢出报错。
 */
public record PageQuery(
        @Schema(description = "页码，从 1 开始", defaultValue = "1") Integer page,
        @Schema(description = "每页条数，最大 500", defaultValue = "20") Integer size) {

    public static final int MAX_SIZE = 500;

    public PageQuery {
        size = size == null || size < 1 ? 20 : Math.min(size, MAX_SIZE);
        page = page == null || page < 1 ? 1 : Math.min(page, Integer.MAX_VALUE / size);
    }

    /** 跳过的条数（手写 SQL 的 OFFSET）。 */
    public int offset() {
        return (page - 1) * size;
    }

    /** 内存分页：列表已经筛选、排好序。 */
    public <T> PageResult<T> slice(List<T> all) {
        int from = Math.min(all.size(), offset());
        return new PageResult<>(all.subList(from, Math.min(all.size(), from + size)), all.size(), page, size);
    }

    public static PageQuery of(int page, int size) {
        return new PageQuery(page, size);
    }

    public Pageable pageable(Sort sort) {
        return PageRequest.of(page - 1, size, sort);
    }

    public Pageable pageable() {
        return pageable(Sort.by(Sort.Direction.DESC, "id"));
    }

    public static <E, R> PageResult<R> result(Page<E> page, Function<? super E, ? extends R> mapper) {
        return new PageResult<>(page.getContent().stream().<R>map(mapper).toList(), page.getTotalElements(),
                page.getNumber() + 1, page.getSize());
    }
}
