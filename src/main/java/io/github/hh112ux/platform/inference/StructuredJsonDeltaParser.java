package io.github.hh112ux.platform.inference;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.Consumer;

import io.github.hh112ux.platform.kernel.StructuredDelta;

/**
 * Incrementally extracts decoded candidate text from a schema-guided JSON stream shaped like
 * {@code {"candidates":[{"text":"...","length":12}, ...]}}.
 *
 * <p>The parser is character-driven, so provider chunks may split keys, escapes, unicode escapes
 * or surrogate pairs at any boundary. Keys inside a candidate object may appear in any order.
 * Malformed input never throws here: post-execution validation remains the authority for
 * {@code OUTPUT_INVALID}.</p>
 */
final class StructuredJsonDeltaParser implements Consumer<String> {
    private enum State {
        START, DONE, OBJECT_KEY_OR_END, OBJECT_COLON, OBJECT_VALUE,
        OBJECT_COMMA_OR_END, ARRAY_VALUE_OR_END, ARRAY_COMMA_OR_END,
        KEY_STRING, STRING_VALUE, CANDIDATE_TEXT, SCALAR
    }

    private static final class Frame {
        final boolean array;
        final boolean candidatesArray;
        final int candidateIndex;
        int count;

        Frame(boolean array, boolean candidatesArray, int candidateIndex) {
            this.array = array;
            this.candidatesArray = candidatesArray;
            this.candidateIndex = candidateIndex;
        }
    }

    private final Consumer<StructuredDelta> sink;
    private final Deque<Frame> stack = new ArrayDeque<>();
    private final StringBuilder token = new StringBuilder();
    private State state = State.START;
    private String currentKey = "";
    private int candidateIndex;
    private int unicodeRemaining;
    private int unicodeValue;
    private boolean stringEscaped;
    private boolean invalid;

    public StructuredJsonDeltaParser(Consumer<StructuredDelta> sink) {
        this.sink = sink == null ? ignored -> { } : sink;
    }

    @Override
    public void accept(String chunk) {
        if (invalid || chunk == null || chunk.isEmpty()) return;
        for (int index = 0; index < chunk.length(); index++) {
            process(chunk.charAt(index));
            if (state == State.DONE || invalid) break;
        }
        if (!invalid && state == State.CANDIDATE_TEXT) flushText();
    }

    private void process(char c) {
        switch (state) {
            case START -> {
                if (Character.isWhitespace(c)) return;
                if (c == '{') {
                    stack.push(new Frame(false, false, 0));
                    state = State.OBJECT_KEY_OR_END;
                } else {
                    invalid = true;
                }
            }
            case DONE -> { }
            case OBJECT_KEY_OR_END -> {
                if (Character.isWhitespace(c)) return;
                if (c == '}') {
                    closeFrame();
                } else if (c == '"') {
                    token.setLength(0);
                    stringEscaped = false;
                    state = State.KEY_STRING;
                } else {
                    invalid = true;
                }
            }
            case KEY_STRING, CANDIDATE_TEXT -> acceptStringChar(c);
            case OBJECT_COLON -> {
                if (Character.isWhitespace(c)) return;
                if (c == ':') {
                    state = State.OBJECT_VALUE;
                } else {
                    invalid = true;
                }
            }
            case OBJECT_VALUE -> {
                if (Character.isWhitespace(c)) return;
                startValue(c);
            }
            case OBJECT_COMMA_OR_END -> {
                if (Character.isWhitespace(c)) return;
                if (c == ',') {
                    state = State.OBJECT_KEY_OR_END;
                } else if (c == '}') {
                    closeFrame();
                } else {
                    invalid = true;
                }
            }
            case ARRAY_VALUE_OR_END -> {
                if (Character.isWhitespace(c)) return;
                if (c == ']') {
                    closeFrame();
                } else {
                    startValue(c);
                }
            }
            case ARRAY_COMMA_OR_END -> {
                if (Character.isWhitespace(c)) return;
                if (c == ',') {
                    state = State.ARRAY_VALUE_OR_END;
                } else if (c == ']') {
                    closeFrame();
                } else {
                    invalid = true;
                }
            }
            case STRING_VALUE -> {
                if (stringEscaped) {
                    stringEscaped = false;
                } else if (c == '\\') {
                    stringEscaped = true;
                } else if (c == '"') {
                    valueCompleted();
                }
            }
            case SCALAR -> {
                if (c == ',' || c == '}' || c == ']' || Character.isWhitespace(c)) {
                    valueCompleted();
                    process(c);
                }
            }
        }
    }

    private void acceptStringChar(char c) {
        if (unicodeRemaining > 0) {
            int digit = Character.digit(c, 16);
            if (digit < 0) {
                invalid = true;
                return;
            }
            unicodeValue = (unicodeValue << 4) + digit;
            if (--unicodeRemaining == 0) append((char) unicodeValue);
        } else if (stringEscaped) {
            stringEscaped = false;
            switch (c) {
                case 'u' -> {
                    unicodeRemaining = 4;
                    unicodeValue = 0;
                }
                case '"', '\\', '/' -> append(c);
                case 'b' -> append('\b');
                case 'f' -> append('\f');
                case 'n' -> append('\n');
                case 'r' -> append('\r');
                case 't' -> append('\t');
                default -> invalid = true;
            }
        } else if (c == '\\') {
            stringEscaped = true;
        } else if (c == '"') {
            if (state == State.KEY_STRING) {
                currentKey = token.toString();
                state = State.OBJECT_COLON;
            } else {
                flushText();
                valueCompleted();
            }
            token.setLength(0);
        } else if (c < 0x20) {
            invalid = true;
        } else {
            append(c);
        }
    }

    private void append(char c) {
        // PostgreSQL JSONB cannot store NUL or unpaired surrogates. Never publish them as previews.
        boolean high = !token.isEmpty() && Character.isHighSurrogate(token.charAt(token.length() - 1));
        if (c == 0 || high != Character.isLowSurrogate(c)) {
            invalid = true;
            return;
        }
        token.append(c);
    }

    private void flushText() {
        int end = token.length();
        if (end > 0 && Character.isHighSurrogate(token.charAt(end - 1))) end--;
        if (end == 0) return;
        sink.accept(new StructuredDelta(candidateIndex, token.substring(0, end)));
        token.delete(0, end);
    }

    private void startValue(char c) {
        Frame parent = stack.peek();
        if (c == '{') {
            int childCandidateIndex = 0;
            if (state == State.ARRAY_VALUE_OR_END && parent != null && parent.array && parent.candidatesArray
                    && parent.count < 3) {
                childCandidateIndex = parent.count + 1;
            }
            stack.push(new Frame(false, false, childCandidateIndex));
            state = State.OBJECT_KEY_OR_END;
        } else if (c == '[') {
            boolean candidatesArray = state == State.OBJECT_VALUE && parent != null && !parent.array
                    && stack.size() == 1 && "candidates".equals(currentKey);
            stack.push(new Frame(true, candidatesArray, 0));
            state = State.ARRAY_VALUE_OR_END;
        } else if (c == '"') {
            if (state == State.OBJECT_VALUE && parent != null && !parent.array
                    && parent.candidateIndex >= 1 && parent.candidateIndex <= 3
                    && "text".equals(currentKey)) {
                candidateIndex = parent.candidateIndex;
                token.setLength(0);
                stringEscaped = false;
                state = State.CANDIDATE_TEXT;
            } else {
                stringEscaped = false;
                state = State.STRING_VALUE;
            }
        } else {
            state = State.SCALAR;
        }
    }

    private void closeFrame() {
        if (!stack.isEmpty()) stack.pop();
        valueCompleted();
    }

    private void valueCompleted() {
        if (stack.isEmpty()) {
            state = State.DONE;
            return;
        }
        Frame parent = stack.peek();
        if (parent.array) {
            parent.count++;
            state = State.ARRAY_COMMA_OR_END;
        } else {
            state = State.OBJECT_COMMA_OR_END;
        }
    }
}
