package io.github.hh112ux.platform.runtime;

public enum RunMode {
    SYNC,
    ASYNC;

    @com.fasterxml.jackson.annotation.JsonCreator
    public static RunMode parse(String value) {
        return valueOf(value.toUpperCase(java.util.Locale.ROOT));
    }
}
