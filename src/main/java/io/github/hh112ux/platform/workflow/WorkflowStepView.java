package io.github.hh112ux.platform.workflow;

import tools.jackson.databind.JsonNode;

public record WorkflowStepView(int ordinal, String stepKey, String capabilityId,
                               int capabilityVersion, long bindingRevision, JsonNode inputTemplate,
                               WorkflowApproval approval, WorkflowReadTool readTool) {
}
