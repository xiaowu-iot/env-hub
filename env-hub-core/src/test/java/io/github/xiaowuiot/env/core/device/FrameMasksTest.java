package io.github.xiaowuiot.env.core.device;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class FrameMasksTest {

    @Test
    void passwordMaskedOtherFieldsKept() {
        String frame = "##0101QN=20240601085857223;ST=31;CN=2011;PW=123456;MN=88888880000000001;Flag=5;"
                + "CP=&&DataTime=20240601085857;w01018-Rtd=1.0&&ABCD";
        assertThat(FrameMasks.maskPassword(frame))
                .isEqualTo(frame.replace("PW=123456", "PW=******"));
        // 新密码已经是星号、字段名里带 PW 的不误伤；空密码原样
        String newPw = "QN=1;CN=1072;PW=12;MN=1;CP=&&NewPW=****************&&";
        assertThat(FrameMasks.maskPassword(newPw)).isEqualTo("QN=1;CN=1072;PW=******;MN=1;CP=&&NewPW=****************&&");
        assertThat(FrameMasks.maskPassword("QN=1;PW=;MN=1")).isEqualTo("QN=1;PW=;MN=1");
        assertThat(FrameMasks.maskPassword((String) null)).isNull();
    }
}
