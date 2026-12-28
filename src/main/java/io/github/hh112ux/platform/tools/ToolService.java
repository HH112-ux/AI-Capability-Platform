package io.github.hh112ux.platform.tools;

import java.util.List;
import java.util.UUID;

import io.github.hh112ux.platform.common.FailureCode;
import io.github.hh112ux.platform.access.Caller;
import io.github.hh112ux.platform.catalog.CapabilityRepository;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.runtime.JsonSchemaService;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class ToolService {

    private final WorkflowToolAccess grants;
    private final ToolRepository repository;
    private final ToolGateway gateway;
    private final JsonSchemaService schemas;
    private final ObjectMapper mapper;
    private final ToolProperties properties;

    public ToolService(ToolRepository repository, ToolGateway gateway, JsonSchemaService schemas,
                       ObjectMapper mapper, ToolProperties properties, WorkflowToolAccess grants) {
        this.grants = grants;
        this.repository = repository;
        this.gateway = gateway;
        this.schemas = schemas;
        this.mapper = mapper;
        this.properties = properties;
    }

    public ToolView register(Caller caller, ToolRegistrationRequest request) {
        caller.require("tools.manage");
        if (request.effect() == ToolEffect.WRITE) {
            throw ApiException.forbidden("Write operations require an authoritative execution and receipt provider.");
        }
        ToolEndpointValidator.validate(request.endpoint(), properties);
        schemas.validateSchema(schemas.parseSchema(request.inputSchema()));
        schemas.validateSchema(schemas.parseSchema(request.outputSchema()));
        return repository.register(caller, request);
    }

    public List<ToolView> list(Caller caller) {
        caller.require("tools.read");
        return repository.list(caller);
    }

    public ToolView get(Caller caller, String toolKey, int version) {
        caller.require("tools.read");
        return repository.requireActive(caller, toolKey, version);
    }

    public void disable(Caller caller, String toolKey, int version) {
        caller.require("tools.manage");
        repository.disable(caller, toolKey, version);
    }

    public ToolInvocationResponse invoke(Caller caller, String toolKey, int version, String idempotencyKey,
                                         ToolInvocationRequest request) {
        caller.require("tools.execute");
        ToolView tool = repository.requireActive(caller, toolKey, version);
        grants.requireStandalone(caller, tool.toolId());
        return dispatch(caller, tool, idempotencyKey, request);
    }

    public ToolInvocationResponse readForStep(Caller caller, ToolView tool, String workflow, String step,
                                               String capability, int version, long revision,
                                               String key, ToolInvocationRequest request) {
        grants.requireStep(caller, workflow, step, capability, version, revision, tool, null);
        if (!tool.endpoint().equals("stub://echo")) {
            throw ApiException.forbidden("Only the local echo check is enabled for workflow reads.");
        }
        return dispatch(caller, tool, key, request);
    }

    ToolInvocationResponse readForAgent(Caller caller, ToolView tool, String key, ToolInvocationRequest request) {
        caller.require("tools.execute");
        if (!"stub://echo".equals(tool.endpoint()) && !"stub://uppercase".equals(tool.endpoint())) {
            throw ApiException.forbidden("Only local agent tools are enabled.");
        }
        return dispatch(caller, tool, key, request);
    }

    private ToolInvocationResponse dispatch(Caller caller, ToolView tool, String idempotencyKey,
                                             ToolInvocationRequest request) {
        String toolKey = tool.toolKey();
        int version = tool.version();
        if (tool.effect() != ToolEffect.READ_ONLY) {
            throw ApiException.forbidden("Only READ_ONLY tools can be invoked.");
        }
        JsonSchemaService.ValidationResult inputValidation = schemas.validate(tool.inputSchema().toString(), request.input());
        if (!inputValidation.valid()) {
            throw new ApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY, "INVALID_TOOL_INPUT",
                    String.join(" ", inputValidation.errors()));
        }
        var canonical = mapper.createObjectNode();
        canonical.put("toolKey", toolKey);
        canonical.put("version", version);
        canonical.set("input", request.input().deepCopy());
        String requestHash = CapabilityRepository.sha256(CapabilityRepository.canonicalJson(canonical));
        ToolRepository.InvocationStart started = repository.start(caller, tool, idempotencyKey, requestHash, request.input());
        if (started.existing()) {
            return started.response();
        }
        try {
            ToolGateway.CallResult call = gateway.call(tool, request.input());
            if (!call.successful()) {
                return repository.fail(caller, started.response().invocationId(), "TOOL_UPSTREAM_ERROR",
                        "The registered tool returned an unsuccessful status.", call.providerStatus(),
                        validation(false, List.of("The registered tool returned an unsuccessful status.")), started.leaseEpoch());
            }
            JsonNode output = parseOutput(call.body());
            JsonSchemaService.ValidationResult outputValidation = schemas.validate(tool.outputSchema().toString(), output);
            JsonNode validation = validation(outputValidation);
            if (!outputValidation.valid()) {
                return repository.fail(caller, started.response().invocationId(), "TOOL_OUTPUT_INVALID",
                        "The tool output did not satisfy its contract.", call.providerStatus(), validation, started.leaseEpoch());
            }
            return repository.complete(caller, started.response().invocationId(), output, validation, call.providerStatus(), started.leaseEpoch());
        } catch (ApiException exception) {
            return repository.fail(caller, started.response().invocationId(), FailureCode.safe(exception.code()), "The tool invocation failed.", null,
                    validation(false, List.of("The tool invocation failed.")), started.leaseEpoch());
        } catch (RuntimeException exception) {
            return repository.fail(caller, started.response().invocationId(), "TOOL_EXECUTION_FAILED",
                    "The tool call failed while applying its registered contract.", null,
                    validation(false, List.of("The tool call did not return a valid response.")), started.leaseEpoch());
        }
    }

    public ToolInvocationResponse getInvocation(Caller caller, UUID invocationId) {
        caller.require("tools.read");
        return repository.requireInvocation(caller, invocationId);
    }

    private JsonNode parseOutput(String body) {
        try {
            return mapper.readTree(body);
        } catch (JacksonException exception) {
            throw ApiException.unavailable("TOOL_OUTPUT_INVALID", "The tool returned a response that is not valid JSON.");
        }
    }

    private JsonNode validation(JsonSchemaService.ValidationResult result) {
        return validation(result.valid(), result.errors());
    }

    private JsonNode validation(boolean valid, List<String> errors) {
        var output = mapper.createObjectNode().put("valid", valid);
        var values = mapper.createArrayNode();
        errors.forEach(values::add);
        output.set("errors", values);
        return output;
    }
}
