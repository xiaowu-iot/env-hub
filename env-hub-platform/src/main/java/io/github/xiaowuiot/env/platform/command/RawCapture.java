package io.github.xiaowuiot.env.platform.command;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/**
 * 临时抓包任务：平台建，接入节点读到后把这台数采仪收发的报文写进 eh_raw_frame，过期后清理。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_raw_capture")
public class RawCapture {

    @Id
    private Long id;
    private Long dauId;
    private String mn;
    private Instant startedAt;
    private Instant endsAt;
    private int maxFrames;
    private int frameCount;
    private String createdBy;
    private Instant createdAt;
}
