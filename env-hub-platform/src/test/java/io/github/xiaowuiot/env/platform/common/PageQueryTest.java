package io.github.xiaowuiot.env.platform.common;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class PageQueryTest {

    @Test
    void defaultsAndLimits() {
        PageQuery q = new PageQuery(null, 10_000);
        assertThat(q.page()).isEqualTo(1);
        assertThat(q.size()).isEqualTo(PageQuery.MAX_SIZE);
        assertThat(new PageQuery(-3, 0)).isEqualTo(new PageQuery(1, 20));
    }

    @Test
    void hugePageDoesNotOverflow() {
        // 页码乘每页条数超过 int 时，以前偏移量变成负数，内存分页直接抛异常
        PageQuery q = new PageQuery(Integer.MAX_VALUE, 500);
        assertThat(q.offset()).isNotNegative();
        assertThat(q.pageable().getOffset()).isLessThanOrEqualTo(Integer.MAX_VALUE);
        var result = q.slice(List.of(1, 2, 3));
        assertThat(result.items()).isEmpty();
        assertThat(result.total()).isEqualTo(3);
    }

    @Test
    void sliceInMemory() {
        List<Integer> all = IntStream.rangeClosed(1, 45).boxed().toList();
        assertThat(PageQuery.of(1, 20).slice(all).items()).hasSize(20).startsWith(1);
        assertThat(PageQuery.of(3, 20).slice(all).items()).containsExactly(41, 42, 43, 44, 45);
        assertThat(PageQuery.of(4, 20).slice(all).items()).isEmpty();
        assertThat(PageQuery.of(3, 20).offset()).isEqualTo(40);
    }
}
