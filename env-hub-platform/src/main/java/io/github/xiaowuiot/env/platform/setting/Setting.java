package io.github.xiaowuiot.env.platform.setting;

import io.github.xiaowuiot.env.core.persistence.BaseEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@Entity
@Table(name = "eh_setting")
public class Setting extends BaseEntity {

    private String settingKey;
    private String settingValue;
}
