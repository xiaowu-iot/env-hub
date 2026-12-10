package io.github.xiaowuiot.env.platform.common;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * ID 集合 ↔ 逗号分隔文本。报警规则、通知策略的「生效组织 / 站点」这类小集合，整体读进内存编译，
 * 不需要按单个 ID 查库，用一列文本比关联表简单。
 */
@Converter
public class LongSetConverter implements AttributeConverter<Set<Long>, String> {

    @Override
    public String convertToDatabaseColumn(Set<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return null;
        }
        return new TreeSet<>(ids).stream().map(String::valueOf).collect(Collectors.joining(","));
    }

    @Override
    public Set<Long> convertToEntityAttribute(String text) {
        if (text == null || text.isBlank()) {
            return Set.of();
        }
        return Arrays.stream(text.split(",")).map(String::trim).filter(s -> !s.isEmpty()).map(Long::valueOf)
                .collect(Collectors.toUnmodifiableSet());
    }
}
