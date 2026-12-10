package io.github.xiaowuiot.env.platform.command;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import org.hibernate.annotations.Immutable;

import java.time.Instant;

/**
 * 抓到的一帧报文（接入节点写，平台只读）。
 */
@Getter
@Entity
@Immutable
@Table(name = "eh_raw_frame")
public class RawFrame {

    @Id
    private Long id;
    private Long captureId;
    private String direction;
    private String frame;
    private String cn;
    private boolean crcOk;
    private boolean decrypted;
    private boolean decryptFailed;
    private Instant receivedAt;
}
