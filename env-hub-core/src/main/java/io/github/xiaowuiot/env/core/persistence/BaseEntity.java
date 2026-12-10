package io.github.xiaowuiot.env.core.persistence;

import io.github.xiaowuiot.env.core.common.Ids;
import jakarta.persistence.Column;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;
import java.util.Objects;

/**
 * 实体基类：雪花 ID（应用侧生成，不依赖数据库自增，便于分库和批量插入）、创建 / 更新时间、乐观锁版本号。
 * <p>
 * 实体用 {@code @Getter @Setter} 而不是 {@code @Data}：{@code @Data} 生成的 equals / hashCode 会遍历所有字段，
 * 对延迟加载的关联会触发查询甚至死循环。这里按 ID 判断相等，未持久化的实例只和自己相等。
 */
@Getter
@Setter
@MappedSuperclass
public abstract class BaseEntity {

    @Id
    private Long id;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    private Long version;

    @PrePersist
    protected void prePersist() {
        if (id == null) {
            id = Ids.next();
        }
        Instant now = Instant.now();
        createdAt = createdAt == null ? now : createdAt;
        updatedAt = now;
    }

    @PreUpdate
    protected void preUpdate() {
        updatedAt = Instant.now();
    }

    @Override
    public final boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        return o instanceof BaseEntity other && id != null && getClass() == other.getClass() && id.equals(other.id);
    }

    @Override
    public final int hashCode() {
        return Objects.hashCode(getClass());
    }
}
