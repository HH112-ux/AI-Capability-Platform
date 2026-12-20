package io.github.hh112ux.platform.tools;

import io.github.hh112ux.platform.access.Caller;

public record ToolProposalDecided(Caller reviewer, ToolProposalView proposal) {
}
