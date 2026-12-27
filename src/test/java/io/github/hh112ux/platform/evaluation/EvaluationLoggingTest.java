package io.github.hh112ux.platform.evaluation;

import static org.mockito.Mockito.*;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.common.LogProbe;
import io.github.hh112ux.platform.operations.WorkerHeartbeat;
import io.github.hh112ux.platform.runtime.RuntimeProperties;
import org.junit.jupiter.api.Test;

class EvaluationLoggingTest {
    @Test
    void errorFieldsDiscardUntrustedCodeAndMessage() {
        var repository = mock(EvaluationRepository.class);
        var service = new EvaluationService(repository, null, null, null, null, null,
                null, null, null, null, null, null);
        var work = new EvaluationRepository.EvaluationWork(UUID.randomUUID(), "tenant", "app", 1, "worker");
        when(repository.execution(work)).thenThrow(ApiException.badRequest(LogProbe.MARKER, LogProbe.MARKER));
        service.execute(work, "worker");
        verify(repository).fail(work, "UNCLASSIFIED", "The evaluation could not be completed.");
    }

    @Test
    void claimAndVirtualThreadFailure() {
        var repository = mock(EvaluationRepository.class);
        var service = mock(EvaluationService.class);
        var properties = mock(RuntimeProperties.class);
        when(properties.leaseDuration()).thenReturn(Duration.ofSeconds(30));
        var work = new EvaluationRepository.EvaluationWork(UUID.randomUUID(), "tenant", "app", 1, "worker");
        when(repository.claim(anyString(), anyInt())).thenThrow(LogProbe.failure()).thenReturn(Optional.of(work));
        doThrow(LogProbe.failure()).when(service).execute(eq(work), anyString());
        try (var probe = new LogProbe(EvaluationWorkerService.class.getName())) {
            var worker = new EvaluationWorkerService(repository, service, properties, mock(WorkerHeartbeat.class), "test");
            try {
                worker.poll();
                worker.poll();
            } finally {
                worker.shutdown();
            }
            probe.check("Evaluation worker could not claim a run errorCategory=internal",
                    "Evaluation worker failed evaluationRunId=" + work.evaluationRunId() + " errorCategory=internal");
        }
    }
}
