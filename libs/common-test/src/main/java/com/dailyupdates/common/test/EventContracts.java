package com.dailyupdates.common.test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import com.networknt.schema.InputFormat;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;

/** Checks an event against its JSON Schema in contracts/events. */
public final class EventContracts {

    private EventContracts() {
    }

    public static List<String> problems(String topic, String event) {
        try {
            Path folder = Path.of("").toAbsolutePath();
            while (!Files.exists(folder.resolve("contracts/events"))) {
                folder = folder.getParent();
            }
            String schema = Files.readString(folder.resolve("contracts/events/" + topic + ".schema.json"));
            return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                    .getSchema(schema).validate(event, InputFormat.JSON)
                    .stream().map(Object::toString).toList();
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
