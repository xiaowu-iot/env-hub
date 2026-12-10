package io.github.xiaowuiot.env.platform.ledger;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

/**
 * 因子字典的一行。两版（2017 / 2025）分别存：同一编码在两版里含义可能不同。builtin 的来自协议库附录 B，只读。
 */
@Getter
@Setter
@Entity
@Table(name = "eh_factor")
public class Factor extends BaseEntity {

    /** 标准版本：2017 / 2025 */
    private String stdVersion;
    private String code;
    /** 协议库 Hj212Factors.Category 的枚举名 */
    private String category;
    private String nameZh;
    private String nameEn;
    private String unit;
    private String couUnit;
    private String dataType;
    @Column(name = "code_2005")
    private String code2005;
    private boolean builtin;
    private boolean enabled;
}
