package io.github.xiaowuiot.env.ai.model;

/**
 * token 用量。
 */
public record TokenUsage(int input, int output) {

    public static final TokenUsage ZERO = new TokenUsage(0, 0);

    public TokenUsage plus(TokenUsage o) {
        return o == null ? this : new TokenUsage(input + o.input, output + o.output);
    }

    public long total() {
        return (long) input + output;
    }
}
