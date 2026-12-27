package io.github.hh112ux.platform.inference;

import io.github.hh112ux.platform.kernel.CapabilityExecutor.Dispatch;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.time.Duration;
import java.time.Instant;

import io.github.hh112ux.platform.catalog.ApplicationCapability;
import io.github.hh112ux.platform.catalog.CapabilityRelease;
import io.github.hh112ux.platform.common.ApiException;
import io.github.hh112ux.platform.kernel.StructuredDelta;
import io.github.hh112ux.platform.runtime.BillingProperties;
import java.util.function.Consumer;
import org.springframework.stereotype.Service;

@Service
public class ModelGateway implements PlatformModel {
    private final ModelProperties properties;
    private final BillingProperties billing;
    private final ChatCompletionClient client;
    private final ModelCallExecutor executor;
    private final ModelRoutes routes;
    private final java.util.concurrent.ConcurrentMap<String, Instant> unhealthyUntil = new java.util.concurrent.ConcurrentHashMap<>();

    ModelGateway(ChatCompletionClient client, ModelProperties properties, BillingProperties billing,
                 ModelRoutes routes, ModelCallExecutor executor) {
        this.client = client;
        this.properties = properties;
        this.billing = billing;
        this.routes = routes;
        this.executor = executor;
    }

    /** Invoked after acquiring a slot for every dispatch, including retries and fallback. */
    @FunctionalInterface
    public interface DispatchGuard {
        void check(boolean firstCall);
    }

    /** A later dispatch was denied. Keep the safe error codes from the calls already sent. */
    public static final class RetryBlocked extends io.github.hh112ux.platform.kernel.DispatchDenied {
        RetryBlocked(ApiException denial, List<String> failureCodes) {
            super(denial, failureCodes);
        }
    }

    public Completion complete(CapabilityRelease release, ApplicationCapability binding,
                               String systemPrompt, String userPrompt, String schema,
                               Duration remaining, DispatchGuard beforeProviderCall) {
        return invoke(new Request("", binding.applicationId(), schema == null ? binding.textModel() : binding.extractionModel(),
                schema == null ? Task.GENERATE : Task.EXTRACT, systemPrompt, userPrompt, schema,
                binding.maximumOutputTokens(), binding.budgetLimit(), java.time.Instant.now().plus(remaining)),
                dispatch -> beforeProviderCall.check(dispatch.first()), null, null);
    }

    @Override
    public Completion invoke(Request request, Consumer<Dispatch> guard, Runnable checkpoint, Consumer<String> delta) {
        return invokeInternal(request, guard, checkpoint, request.task() == Task.GENERATE ? delta : null, null);
    }

    @Override
    public Completion invokeStructured(Request request, Consumer<Dispatch> guard, Runnable checkpoint,
                                       Consumer<StructuredDelta> delta) {
        if (request.schema() == null) throw new IllegalArgumentException("A candidate stream requires a schema.");
        return invokeInternal(request, guard, checkpoint, null, delta);
    }

    private Completion invokeInternal(Request request, Consumer<Dispatch> guard, Runnable checkpoint,
                                      Consumer<String> textDelta, Consumer<StructuredDelta> structuredDelta) {
        var route = routes.resolve(request, executor);
        String requestedModel = route.primary();
        String userPrompt = request.input();
        boolean named = requestedModel.startsWith("@");
        if (!request.deadline().isAfter(Instant.now())) {
            throw ApiException.unavailable("RUN_TIMEOUT", "The model deadline has expired.");
        }
        checkBudget(request, route);
        if (!named && properties.stub()) {
            guard.accept(new Dispatch(requestedModel, 1, properties.mode(), requestedModel));
            String response = deterministic(userPrompt, request.schema());
            if (structuredDelta != null) new StructuredJsonDeltaParser(structuredDelta).accept(response);
            return new Completion(requestedModel, response,
                    Math.max(1, Math.ceilDiv(userPrompt.length(), 4)),
                    Math.max(1, Math.ceilDiv(userPrompt.length(), 8)), 0, true, false, requestedModel);
        }
        var remaining = Duration.between(java.time.Instant.now(), request.deadline());
        boolean stream = textDelta != null || structuredDelta != null;
        try {
            // Short passive cooldown after exhausting all retries on a single deployment.
            var health = unhealthyUntil.get(requestedModel);
            if (health != null && health.isAfter(Instant.now()) && route.fallback() == null) {
                throw ApiException.unavailable("MODEL_UNAVAILABLE", "The deployment is cooling down.");
            }
            var execution = route.calls().execute(requestedModel, remaining, attempt -> {
                String id = attempt.resource();
                guard.accept(new Dispatch(id, attempt.number(), named ? routes.provider(id) : properties.mode(),
                        named ? routes.model(id) : id));
            }, checkpoint, (target, timeout) -> {
                var adapter = named ? routes.client(target) : client;
                String model = named ? routes.model(target) : target;
                if (!stream) return completeWithin(adapter, model, request, timeout, checkpoint);
                // The first delta is persisted synchronously. From then on even a retryable
                // transport error is terminal. No second provider can append to this answer.
                var visible = new java.util.concurrent.atomic.AtomicBoolean();
                try {
                    if (structuredDelta != null) {
                        var parser = new StructuredJsonDeltaParser(part -> {
                            visible.set(true);
                            structuredDelta.accept(part);
                        });
                        return adapter.stream(model, request.system(), userPrompt, request.schema(),
                                request.maximumTokens(), timeout, checkpoint, parser);
                    }
                    return adapter.stream(model, request.system(), userPrompt,
                            request.maximumTokens(), timeout, checkpoint, part -> {
                                visible.set(true);
                                textDelta.accept(part);
                            });
                } catch (ModelCallFailure failure) {
                    if (visible.get()) throw ModelCallFailure.invalidResponse("STREAM_INTERRUPTED");
                    throw failure;
                }
            });
            unhealthyUntil.remove(execution.model());
            var reply = execution.value();
            boolean missing = reply.input() < 0 || reply.output() < 0;
            if (stream && missing) throw ApiException.unavailable("USAGE_UNKNOWN", "Stream ended without usage.");
            long input = reply.input() < 0 ? Math.max(1, Math.ceilDiv(userPrompt.length() + request.system().length(), 4)) : reply.input();
            long output = reply.output() < 0 ? Math.max(1, Math.ceilDiv(reply.text().length(), 4)) : reply.output();
            return completion(route.calls(), execution, reply.text(), input, output, missing, reply.id());
        } catch (ModelCallFailure failure) {
            if (named && failure.retryable() && route.fallback() == null) {
                unhealthyUntil.put(requestedModel, Instant.now().plusSeconds(2));
            }
            throw ApiException.unavailable(failure.code(), "The model provider did not complete the request.");
        }
    }

    private ChatCompletionClient.Reply completeWithin(ChatCompletionClient adapter, String model, Request request,
                                                        Duration timeout, Runnable checkpoint) {
        long deadline = System.nanoTime() + timeout.toNanos();
        var future = new java.util.concurrent.FutureTask<>(() -> adapter.call(model, request.system(), request.input(),
                request.schema(), request.maximumTokens(), timeout));
        Thread.startVirtualThread(future);
        try {
            while (true) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) throw ModelCallFailure.timeout("MODEL_TIMEOUT");
                try {
                    return future.get(Math.min(remaining, 150_000_000L), java.util.concurrent.TimeUnit.NANOSECONDS);
                } catch (java.util.concurrent.TimeoutException waiting) {
                    if (checkpoint != null) checkpoint.run();
                }
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw ModelCallFailure.interrupted();
        } catch (java.util.concurrent.ExecutionException failure) {
            throw ModelCallFailure.from(failure);
        } finally {
            future.cancel(true);
        }
    }

    private void checkBudget(Request request, ModelRoutes.Route route) {
        long bound = (long) request.input().getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                + request.system().getBytes(java.nio.charset.StandardCharsets.UTF_8).length
                + (request.schema() == null ? 0 : request.schema().getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
        try {
            long primary = billing.cost(route.primary(), bound, request.maximumTokens());
            long fallback = route.fallback() == null || route.primary().equals(route.fallback()) ? 0
                    : billing.cost(route.fallback(), bound, request.maximumTokens());
            long required = Math.addExact(Math.multiplyExact(primary, properties.retryAttempts() + 1L), fallback);
            if (request.budget() > 0 && required <= request.budget()) return;
        } catch (ArithmeticException overflow) {
            // An unrepresentable cost cannot fit any binding.
        }
        throw ApiException.conflict("BUDGET_EXCEEDED", "The model plan exceeds the remaining reservation.");
    }

    private Completion completion(ModelCallExecutor calls, ModelCallExecutor.Execution<?> execution, String text,
                                  long inputTokens, long outputTokens, boolean usageEstimated,
                                  String providerRequestId) {
        boolean attemptedModelsPriced = execution.attemptedModels().stream().allMatch(billing::ratesConfigured);
        boolean estimated = usageEstimated || execution.failedProviderAttempts() > 0 || !attemptedModelsPriced;
        long cost = billing.ratesConfigured(execution.model())
                ? billing.cost(execution.model(), inputTokens, outputTokens) : 0;
        calls.recordUsage(execution, inputTokens, outputTokens, cost, estimated, attemptedModelsPriced);
        return new Completion(execution.model(), text, inputTokens, outputTokens, cost, estimated,
                attemptedModelsPriced, providerRequestId == null ? "" : providerRequestId,
                execution.requestedModel(), execution.providerAttempts(), execution.failedProviderAttempts(),
                execution.fallbackUsed(), execution.degraded(), execution.failureCodes());
    }

    private String deterministic(String prompt, String schema) {
        if (schema == null) {
            String cleaned = prompt == null ? "" : prompt.strip();
            return tools.jackson.databind.json.JsonMapper.builder().build().createObjectNode()
                    .put("text", "离线模型桩已收到请求：" + cleaned).toString();
        }
        try {
            tools.jackson.databind.json.JsonMapper mapper = tools.jackson.databind.json.JsonMapper.builder().build();
            tools.jackson.databind.JsonNode root = mapper.readTree(prompt);
            if (CourseProfileExecutor.usesOutputSchema(schema)) {
                return deterministicCourseProfile(mapper, root);
            }
            if (root.has("scene") && root.has("fields")) {
                return deterministicTextCandidates(mapper, root);
            }
            String text = root.path("text").asString("");
            tools.jackson.databind.node.ObjectNode fields = mapper.createObjectNode();
            for (tools.jackson.databind.JsonNode field : root.path("fields")) {
                String name = field.path("name").asString("");
                String description = field.path("description").asString("");
                String labeledText = textAfterLabel(text, name, description);
                String type = field.path("type").asString("string");
                if (type.equals("string")) {
                    String value = enumValue(field.path("enum"), text);
                    if (value == null) {
                        value = labeledText;
                    }
                    if (value == null) {
                        fields.putNull(name);
                    } else {
                        fields.put(name, value);
                    }
                } else if (type.equals("integer") || type.equals("number")) {
                    var matcher = java.util.regex.Pattern.compile(
                                    "(?<![\\p{L}\\d.])[+-]?(?:\\d{1,3}(?:,\\d{3})+|\\d+)(?:\\.\\d+)?(?![\\p{L}\\d.])")
                            .matcher(labeledText == null ? text : labeledText);
                    if (matcher.find()) {
                        String number = matcher.group().replace(",", "");
                        if (type.equals("integer")) {
                            try {
                                fields.put(name, Long.parseLong(number));
                            } catch (NumberFormatException exception) {
                                fields.putNull(name);
                            }
                        } else {
                            fields.put(name, Double.parseDouble(number));
                        }
                    } else {
                        fields.putNull(name);
                    }
                } else if (type.equals("boolean")) {
                    String value = labeledText == null ? text : labeledText;
                    if (value.matches("(?is).*\\b(true|yes|enabled)\\b.*")) {
                        fields.put(name, true);
                    } else if (value.matches("(?is).*\\b(false|no|disabled)\\b.*")) {
                        fields.put(name, false);
                    } else {
                        fields.putNull(name);
                    }
                } else {
                    fields.putNull(name);
                }
            }
            var validation = mapper.createObjectNode();
            validation.put("valid", true);
            validation.set("errors", mapper.createArrayNode());
            var output = mapper.createObjectNode();
            output.set("fields", fields);
            output.set("validation", validation);
            return output.toString();
        } catch (Exception exception) {
            throw ApiException.unavailable("STUB_MODEL_ERROR", "The deterministic model adapter could not read the published field contract.");
        }
    }

    private String deterministicCourseProfile(tools.jackson.databind.json.JsonMapper mapper,
                                              tools.jackson.databind.JsonNode root) {
        String title = clampCodePoints(root.path("title").asString(""), 1, 60, "本课程");
        String category = clampCodePoints(root.path("categoryName").asString(""), 1, 30, "职业技能");
        String summary = clampCodePoints(
                "本课程《" + title + "》围绕" + category + "主题，结合课程章节与课时内容，系统讲解核心概念、方法与典型应用，"
                        + "帮助学员建立清晰的知识框架，并通过循序渐进的学习路径完成实践练习，提升解决实际问题的能力。",
                80, 300, "课程内容结构完整，适合按章节逐步学习与巩固，帮助学员持续积累实践经验。");
        String audience = "希望系统学习" + category + "相关知识与实践技能的初学者及进阶学习者";
        var output = mapper.createObjectNode();
        output.put("summary", summary);
        output.put("audience", audience);
        var objectives = output.putArray("objectives");
        objectives.add("理解课程核心概念与整体知识框架");
        objectives.add("掌握课程关键方法与实际操作步骤");
        objectives.add("能够结合课程内容完成练习与应用");
        var outline = output.putArray("outline");
        var items = new java.util.LinkedHashSet<String>();
        if (root.path("lessons").isArray()) {
            for (tools.jackson.databind.JsonNode lesson : root.path("lessons")) {
                if (lesson.isObject()) {
                    String adapted = adaptOutlineTitle(lesson.path("title").asString(""));
                    if (adapted != null) {
                        items.add(adapted);
                    }
                }
                if (items.size() >= 6) {
                    break;
                }
            }
        }
        if (items.size() < 3 && root.path("chapters").isArray()) {
            for (tools.jackson.databind.JsonNode chapter : root.path("chapters")) {
                if (chapter.isObject()) {
                    String adapted = adaptOutlineTitle(chapter.path("title").asString(""));
                    if (adapted != null) {
                        items.add(adapted);
                    }
                }
                if (items.size() >= 6) {
                    break;
                }
            }
        }
        for (String fallback : List.of("课程导入与学习目标", "核心知识讲解与案例", "综合练习与学习总结")) {
            if (items.size() >= 3) {
                break;
            }
            items.add(fallback);
        }
        items.forEach(outline::add);
        int level = root.path("level").isIntegralNumber() ? root.path("level").asInt() : 1;
        output.put("difficulty", Math.clamp(level, 1, 3));
        return output.toString();
    }

    private static String adaptOutlineTitle(String raw) {
        String title = raw == null ? "" : raw.strip();
        int length = title.codePointCount(0, title.length());
        if (length < 4) {
            return null;
        }
        if (length > 60) {
            return title.substring(0, title.offsetByCodePoints(0, 60));
        }
        return title;
    }

    private static String clampCodePoints(String value, int min, int max, String fallback) {
        String candidate = value == null ? "" : value;
        if (candidate.codePointCount(0, candidate.length()) < min && fallback != null) {
            candidate = fallback;
        }
        int length = candidate.codePointCount(0, candidate.length());
        if (length > max) {
            candidate = candidate.substring(0, candidate.offsetByCodePoints(0, max));
        }
        return candidate;
    }

    private String deterministicTextCandidates(tools.jackson.databind.json.JsonMapper mapper,
                                               tools.jackson.databind.JsonNode root) {
        TextCandidatesRules.Scene scene = TextCandidatesRules.scene(root);
        if (scene == null) {
            throw ApiException.unavailable("STUB_MODEL_ERROR",
                    "The deterministic model adapter could not read the text candidates contract.");
        }
        int target = Math.clamp(TextCandidatesRules.effectiveLength(root),
                scene.minimumCharacters(), scene.maximumCharacters());
        var forbidden = TextCandidatesRules.effectiveForbiddenTerms(root);
        var required = TextCandidatesRules.effectiveRequiredTerms(root);
        var snippets = new java.util.ArrayList<String>();
        tools.jackson.databind.JsonNode fields = root.path("fields");
        for (String name : fields.propertyNames()) {
            tools.jackson.databind.JsonNode value = fields.get(name);
            if (value.isString()) addCandidateSnippet(snippets, value.asString(), forbidden);
            else if (value.isArray()) {
                for (tools.jackson.databind.JsonNode item : value) {
                    if (item.isString()) addCandidateSnippet(snippets, item.asString(), forbidden);
                }
            }
        }
        String requiredPart = String.join("，", required);
        var openings = List.of("推荐版一：", "关注版二：", "了解版三：");
        var candidates = mapper.createArrayNode();
        for (int index = 0; index < 3; index++) {
            StringBuilder builder = new StringBuilder(openings.get(index));
            if (!requiredPart.isBlank()) {
                builder.append(requiredPart).append("。");
            }
            for (String snippet : snippets) {
                String addition = snippet + "。";
                if (TextCandidatesRules.codePoints(builder.toString()) +
                        TextCandidatesRules.codePoints(addition) <= target) {
                    builder.append(addition);
                }
            }
            String text = TextCandidatesRules.prefixByCodePoints(builder.toString(), target);
            String filler = "课程内容实用，欢迎了解。";
            while (TextCandidatesRules.codePoints(text) < target) {
                int remaining = target - TextCandidatesRules.codePoints(text);
                text += TextCandidatesRules.prefixByCodePoints(filler, remaining);
            }
            candidates.addObject().put("text", text).put("length", TextCandidatesRules.codePoints(text));
        }
        var output = mapper.createObjectNode();
        output.set("candidates", candidates);
        return output.toString();
    }

    private void addCandidateSnippet(java.util.List<String> snippets, String value,
                                     java.util.List<String> forbiddenTerms) {
        String snippet = value == null ? "" : value.strip();
        if (snippet.isEmpty() || snippets.contains(snippet) || snippets.size() >= 6) return;
        for (String term : forbiddenTerms) {
            if (TextCandidatesRules.containsTerm(snippet, term)) return;
        }
        snippets.add(snippet);
    }

    private String textAfterLabel(String source, String fieldName, String description) {
        var labels = new java.util.LinkedHashSet<String>();
        addLabel(labels, fieldName);
        addLabel(labels, description);
        addLabel(labels, description.replaceFirst("(?i)\\s+(name|amount|count|number|date|time|location|address|status|type)$", ""));
        addLabel(labels, description.replaceFirst("(姓名|名称|金额|数量|编号|日期|时间|地点|地址|状态|类型)$", ""));

        for (String segment : source.split("[,，;；\\n。]")) {
            for (String label : labels) {
                int labelIndex = segment.toLowerCase(java.util.Locale.ROOT)
                        .indexOf(label.toLowerCase(java.util.Locale.ROOT));
                if (labelIndex < 0) {
                    continue;
                }
                String value = segment.substring(labelIndex + label.length())
                        .replaceFirst("^[\\s:=：—-]+", "")
                        .replaceFirst("[\\s。.!?；;]+$", "")
                        .strip();
                if (!value.isEmpty()) {
                    return value;
                }
            }
        }
        return null;
    }

    private String enumValue(tools.jackson.databind.JsonNode choices, String source) {
        if (!choices.isArray()) {
            return null;
        }
        for (tools.jackson.databind.JsonNode choice : choices) {
            String value = choice.asString("");
            if (!value.isEmpty() && source.contains(value)) {
                return value;
            }
        }
        return null;
    }

    private void addLabel(java.util.Set<String> labels, String label) {
        if (label != null && !label.isBlank()) {
            labels.add(label.strip());
        }
    }

    public record Completion(String model, String text, long inputTokens, long outputTokens,
                             long costMicrounits, boolean usageEstimated, boolean pricingConfigured,
                             String providerRequestId, String requestedModel, int providerAttempts,
                             int failedProviderAttempts, boolean fallbackUsed, boolean degraded,
                             List<String> failureCodes) implements PlatformModel.Result {
        public Completion(String model, String text, long inputTokens, long outputTokens,
                          long costMicrounits, boolean usageEstimated, boolean pricingConfigured,
                          String providerRequestId) {
            this(model, text, inputTokens, outputTokens, costMicrounits, usageEstimated, pricingConfigured,
                    providerRequestId, model, 1, 0, false, false, List.of());
        }

        public Completion {
            providerRequestId = providerRequestId == null ? "" : providerRequestId;
            requestedModel = requestedModel == null ? model : requestedModel;
            providerAttempts = Math.max(1, providerAttempts);
            failedProviderAttempts = Math.max(0, failedProviderAttempts);
            failureCodes = failureCodes == null ? List.of() : List.copyOf(failureCodes);
        }

        public Map<String, Object> usage(String currency) {
            var usage = new LinkedHashMap<String, Object>();
            usage.put("model", model);
            usage.put("inputTokens", inputTokens);
            usage.put("outputTokens", outputTokens);
            usage.put("costMicrounits", costMicrounits);
            usage.put("estimated", usageEstimated);
            usage.put("pricingConfigured", pricingConfigured);
            usage.put("currency", currency);
            usage.put("providerRequestId", providerRequestId);
            usage.put("requestedModel", requestedModel);
            usage.put("providerAttempts", providerAttempts);
            usage.put("failedProviderAttempts", failedProviderAttempts);
            usage.put("fallbackUsed", fallbackUsed);
            usage.put("degraded", degraded);
            usage.put("failureCodes", failureCodes);
            return java.util.Collections.unmodifiableMap(usage);
        }
    }
}
