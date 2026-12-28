package io.github.hh112ux.platform.workflow;

import static org.mockito.Mockito.*;

import java.util.Optional;
import java.util.UUID;

import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.common.LogProbe;
import io.github.hh112ux.platform.operations.WorkerHeartbeat;
import org.junit.jupiter.api.Test;

class WorkflowLoggingTest {
    @Test
    void errorFieldsDiscardUntrustedCodeAndMessage() {
        var repository = mock(WorkflowRepository.class);
        var service = new WorkflowService(repository, null, null, null, null, null,
                null, null, null, null, null, null, null, null);
        var work = new WorkflowRepository.Work(UUID.randomUUID(), "tenant", "app", 1, "worker");
        when(repository.snapshot(work)).thenThrow(ApiException.badRequest(LogProbe.MARKER, LogProbe.MARKER));
        service.execute(work);
        verify(repository).fail(work, "UNCLASSIFIED", "The workflow could not be completed.");
    }

    @Test
    void claimDeadlineAndExecutionFailure() {
        var repository = mock(WorkflowRepository.class);
        var service = mock(WorkflowService.class);
        var work = new WorkflowRepository.Work(UUID.randomUUID(), "tenant", "app", 1, "worker");
        when(repository.claim(anyString(), anyInt())).thenThrow(LogProbe.failure()).thenReturn(Optional.of(work));
        doThrow(LogProbe.failure()).when(service).execute(work);
        doThrow(LogProbe.failure()).when(service).expireRuns();
        try (var probe = new LogProbe(WorkflowWorkerService.class.getName())) {
            var worker = new WorkflowWorkerService(repository, service, new WorkflowProperties(0, 0, 0, 0),
                    mock(WorkerHeartbeat.class), "test");
            try {
                worker.poll();
                worker.expireRuns();
                worker.poll();
            } finally {
                worker.shutdown();
            }
            probe.check("Workflow worker could not claim a run errorCategory=internal",
                    "Workflow deadline processing failed errorCategory=internal",
                    "Workflow worker failed workflowRunId=" + work.workflowRunId() + " errorCategory=internal");
        }
    }
}
