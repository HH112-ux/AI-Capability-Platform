package io.github.hh112ux.platform.operations;

public interface WorkerHeartbeat {

    void register(String workerId, String workerKind);

    void unregister(String workerId);
}
