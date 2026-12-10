/**
 * 切帧与版本识别：## + 长度（UTF-8 字节）+ 包尾，Flag 高 6 位识别 2005 / 2017 / 2025，回话用对方版本、下发用设备版本。编解码交给协议库 protocol-hj212。
 */
package io.github.xiaowuiot.env.access.codec;
