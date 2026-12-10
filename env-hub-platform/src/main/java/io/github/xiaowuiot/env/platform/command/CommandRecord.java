package io.github.xiaowuiot.env.platform.command;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import org.hibernate.annotations.Immutable;

import java.time.Instant;

/**
 * 命令记录（接入节点写，平台只读）：每条下发的命令一条，记全过程。
 */
@Getter
@Entity
@Immutable
@Table(name = "eh_command_record")
public class CommandRecord {

    @Id
    private Long id;
    private Long dauId;
    private String mn;
    private String cn;
    private String qn;
    private String stdVersion;
    /** 下发参数 JSON，新密钥已打码 */
    private String payload;
    private String status;
    private Integer qnRtn;
    private Integer exeRtn;
    private int attempts;
    private int dataCount;
    private String error;
    private String source;
    private String operator;
    private Instant sentAt;
    private Instant acceptedAt;
    private Instant finishedAt;
}
