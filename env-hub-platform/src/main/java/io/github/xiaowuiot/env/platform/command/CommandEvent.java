package io.github.xiaowuiot.env.platform.command;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import org.hibernate.annotations.Immutable;

import java.time.Instant;

/**
 * 命令时间线上的一步（接入节点写，平台只读）。
 */
@Getter
@Entity
@Immutable
@Table(name = "eh_command_event")
public class CommandEvent {

    @Id
    private Long id;
    private Long commandId;
    private Instant at;
    /** SENT / RESENT / QN_RTN / DATA / EXE_RTN / TIMEOUT / ERROR */
    private String kind;
    private String summary;
    /** 字段 → 值（JSON） */
    private String data;
}
