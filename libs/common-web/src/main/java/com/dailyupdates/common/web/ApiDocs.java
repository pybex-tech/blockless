package com.dailyupdates.common.web;

import java.util.List;
import java.util.Map;

import io.swagger.v3.core.converter.ModelConverters;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import org.springdoc.core.customizers.OpenApiCustomizer;

/** Adds to each service's API description what springdoc can't see in the controllers. */
class ApiDocs implements OpenApiCustomizer {

    /** What every error looks like. {@link ProblemHandler} writes it. */
    record Problem(String type, String title, int status, String code, String traceId, List<FieldProblem> errors) {
    }

    record FieldProblem(String field, String message) {
    }

    /** The services answer 400 themselves if one of these is missing, so to Spring they are optional. */
    private static final Map<String, String> REQUIRED_HEADERS = Map.of(
            "Idempotency-Key", "Any unique text, new for each thing you create. Send the same one again only to repeat a request that got no answer",
            "If-Match", "The version you last read, such as 3. If someone changed it since, the answer is 412");

    @Override
    public void customise(OpenAPI api) {
        ModelConverters.getInstance(true).readAll(Problem.class).forEach(api::schema);
        api.getPaths().values().stream().flatMap(path -> path.readOperations().stream()).forEach(this::complete);
    }

    private void complete(Operation operation) {
        operation.setTags(operation.getTags().stream().map(tag -> tag.replace("-controller", "")).toList());
        if (operation.getParameters() != null) {
            operation.getParameters().stream().filter(parameter -> REQUIRED_HEADERS.containsKey(parameter.getName()))
                    .forEach(parameter -> parameter.required(true).description(REQUIRED_HEADERS.get(parameter.getName())));
        }
        operation.getResponses().addApiResponse("default", new ApiResponse().description("An error. The code says which one")
                .content(new Content().addMediaType("application/problem+json",
                        new MediaType().schema(new Schema<>().$ref("#/components/schemas/Problem")))));
    }
}
