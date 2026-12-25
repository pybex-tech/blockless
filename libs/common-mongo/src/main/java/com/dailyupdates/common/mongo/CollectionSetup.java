package com.dailyupdates.common.mongo;

import java.time.Duration;
import java.util.List;

import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.IndexDefinition;

/** Creates collections, validators and indexes at startup. Safe to run on every start. */
public class CollectionSetup {

    private final MongoTemplate mongo;

    public CollectionSetup(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    /** Creates the collection if needed and makes MongoDB reject documents missing these fields. */
    public CollectionSetup collection(String name, List<String> requiredFields, IndexDefinition... indexes) {
        if (!mongo.collectionExists(name)) {
            try {
                mongo.createCollection(name);
            } catch (RuntimeException e) {
                if (!mongo.collectionExists(name)) { // another copy of the service may have just created it
                    throw e;
                }
            }
        }
        if (!requiredFields.isEmpty()) {
            mongo.executeCommand(new Document("collMod", name)
                    .append("validator", new Document("$jsonSchema",
                            new Document("bsonType", "object").append("required", requiredFields))));
        }
        for (IndexDefinition index : indexes) {
            mongo.indexOps(name).createIndex(index);
        }
        return this;
    }

    public static Index ascending(String... fields) {
        Index index = new Index().named(String.join("_", fields));
        for (String field : fields) {
            index.on(field, Sort.Direction.ASC);
        }
        return index;
    }

    public static Index expireAfter(String field, Duration age) {
        return new Index().on(field, Sort.Direction.ASC).named(field + "_expiry").expire(age);
    }
}
