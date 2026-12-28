package io.github.hh112ux.platform.inference;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;

import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.runtime.BillingProperties;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Binding slots contain either an R1 model name or @primary[|@candidate]. */
@Component
public final class ModelRoutes {
    record Route(String primary, String fallback, ModelCallExecutor calls) {}
    private record Endpoint(ModelRouting.Deployment spec, ChatCompletionClient client) {}
    private final Map<String, Endpoint> endpoints = new HashMap<>();
    private final Map<String, Route> routes = new java.util.concurrent.ConcurrentHashMap<>();
    private final ModelProperties defaults;
    private final BillingProperties billing;
    private final java.util.Set<String> localOnly;
    private final Semaphore slots;
    private final MeterRegistry metrics;

    ModelRoutes(ModelRouting routing, ModelProperties defaults, Semaphore slots, MeterRegistry metrics,
                ObjectMapper mapper, BillingProperties billing, @Value("${platform.deployment.environment:development}") String environment) {
        this.defaults = defaults;
        this.billing = billing;
        this.localOnly = routing.localOnly();
        this.slots = slots;
        this.metrics = metrics;
        routing.deployments().forEach((id, d) -> {
            if ("production".equalsIgnoreCase(environment) && !d.provider().equals("ollama")
                    && (!billing.hasCloudRates("@" + id) || !d.url().startsWith("https://")
                    || d.apiKey() == null || d.apiKey().isBlank())) {
                throw new IllegalArgumentException("Production deployment requires HTTPS, pricing and credentials");
            }
            endpoints.put("@" + id, new Endpoint(d, new ChatCompletionClient(settings(d, d.model(), null), mapper, null, d.url())));
        });
    }

    private ModelProperties settings(ModelRouting.Deployment d, String primary, String fallback) {
        // Share the wire protocol only. Routing, grants and dispatch snapshots keep the provider identity.
        String protocol = "vllm".equals(d.provider()) ? "openai" : d.provider();
        return new ModelProperties(protocol, d.url(), d.apiKey() == null || d.apiKey().isBlank() ? "local" : d.apiKey(),
                primary, defaults.connectTimeout(), defaults.requestTimeout(), defaults.retryAttempts(),
                defaults.maximumResponseCharacters(), defaults.maximumConcurrentRequests(),
                fallback == null ? List.of(primary) : List.of(primary, fallback),
                defaults.retryBackoff(), defaults.maximumRetryBackoff(), fallback);
    }

    public record DeploymentSummary(String reference, String provider, String model, boolean local,
                                    boolean ratesConfigured) {}

    public List<DeploymentSummary> grantedDeployments(String tenant, String app) {
        var named = endpoints.keySet().stream();
        var legacy = defaults.allowedModels().stream().filter(name -> !name.startsWith("@"));
        return java.util.stream.Stream.concat(named, legacy).sorted()
                .filter(ref -> selectable(tenant, app, ref))
                .map(ref -> {
                    var endpoint = endpoints.get(ref);
                    if (endpoint == null) {
                        return new DeploymentSummary(ref, defaults.mode(), ref,
                                defaults.stub() || "ollama".equals(defaults.mode()), billing.ratesConfigured(ref));
                    }
                    var spec = endpoint.spec();
                    return new DeploymentSummary(ref, spec.provider(), spec.model(), spec.local(),
                            billing.ratesConfigured(ref));
                }).toList();
    }

    public boolean selectable(String tenant, String app, String reference) {
        try {
            validate(tenant, app, reference);
            if (!reference.startsWith("@")) defaults.requireAllowed(reference);
            return true;
        } catch (ApiException | IllegalArgumentException unavailable) {
            return false;
        }
    }

    public void validate(String tenant, String app, String resource) {
        if (tenant.contains("/") || app.contains("/")) throw denied();
        if (!resource.startsWith("@")) {
            if (localOnly.contains(tenant + "/" + app) && !defaults.stub() && !"ollama".equals(defaults.mode())) {
                throw denied();
            }
            if (!defaults.allowedModels().contains(resource)) throw denied();
            return;
        }
        String[] ids = resource.split("[|]", -1);
        if (ids.length > 2) throw denied();
        var primary = require(ids[0], tenant, app);
        if (ids.length == 2) {
            var fallback = require(ids[1], tenant, app);
            if (ids[0].equals(ids[1]) || !primary.provider().equals(fallback.provider())) throw denied();
        }
    }

    private ModelRouting.Deployment require(String id, String tenant, String app) {
        var entry = endpoints.get(id);
        if (entry == null || !entry.spec().grants().contains(tenant + "/" + app)) throw denied();
        if (!entry.spec().local() && localOnly.contains(tenant + "/" + app)) throw denied();
        if (entry.spec().disabled()) throw ApiException.unavailable("MODEL_DISABLED", "Deployment is disabled.");
        return entry.spec();
    }

    private static ApiException denied() {
        return ApiException.forbidden("Model deployment is not granted to this application.");
    }

    public long reservation(String tenant, String app, String resource,
                            io.github.hh112ux.platform.catalog.ApplicationCapability binding,
                            tools.jackson.databind.JsonNode input, BillingProperties billing) {
        if (resource.startsWith("@")) validate(tenant, app, resource);
        return billing.reservationFor(binding, input, defaults.retryAttempts(), defaults.fallbackModel());
    }

    Route resolve(PlatformModel.Request request, ModelCallExecutor legacy) {
        String ref = request.resource();
        if (!ref.startsWith("@")) {
            defaults.requireAllowed(ref);
            validate(request.tenant(), request.application(), ref);
            return new Route(ref, defaults.fallbackModel(), legacy);
        }
        validate(request.tenant(), request.application(), ref);
        return routes.computeIfAbsent(ref, key -> {
            String[] ids = key.split("[|]");
            String fallback = ids.length == 2 ? ids[1] : null;
            var properties = settings(endpoints.get(ids[0]).spec(), ids[0], fallback);
            return new Route(ids[0], fallback, new ModelCallExecutor(properties, slots, metrics));
        });
    }

    ChatCompletionClient client(String id) { return endpoints.get(id).client(); }
    String provider(String id) { return endpoints.get(id).spec().provider(); }
    String model(String id) { return endpoints.get(id).spec().model(); }
}
