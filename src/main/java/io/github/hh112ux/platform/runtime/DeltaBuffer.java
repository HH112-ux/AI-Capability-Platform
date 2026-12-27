package io.github.hh112ux.platform.runtime;

import java.util.function.Consumer;

/** Called serially by the worker. First write is synchronous and establishes the retry fence. */
final class DeltaBuffer implements Consumer<String> {
    private final Consumer<String> persist;
    private final StringBuilder pending = new StringBuilder();
    private long lastWrite;
    private boolean started;

    DeltaBuffer(Consumer<String> persist) { this.persist = persist; }

    @Override
    public void accept(String part) {
        if (part.isEmpty()) return;
        pending.append(part);
        while (pending.length() >= 1024) write(1024);
        if (!started || pending.length() >= 128 || System.nanoTime() - lastWrite >= 80_000_000L) flush();
    }

    void flush() {
        if (!pending.isEmpty()) write(pending.length());
    }

    private void write(int count) {
        if (Character.isHighSurrogate(pending.charAt(count - 1))) count--;
        if (count == 0) return;
        persist.accept(pending.substring(0, count));
        pending.delete(0, count);
        started = true;
        lastWrite = System.nanoTime();
    }
}
