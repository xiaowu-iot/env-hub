package io.github.xiaowuiot.env.ai.model;

import java.util.Objects;

/**
 * 用户消息里的一段内容：文字或图片。
 */
public sealed interface ContentPart {

    record Text(String text) implements ContentPart {
        public Text {
            Objects.requireNonNull(text, "text");
        }
    }

    /**
     * @param mediaType image/jpeg、image/png ……
     * @param base64    不带 data: 前缀的 Base64
     */
    record Image(String mediaType, String base64) implements ContentPart {
        public Image {
            Objects.requireNonNull(mediaType, "mediaType");
            Objects.requireNonNull(base64, "base64");
        }

        @Override
        public String toString() {
            return "Image[" + mediaType + ", " + base64.length() + " chars]";
        }
    }
}
