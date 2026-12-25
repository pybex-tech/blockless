package com.dailyupdates.common.web;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

import com.dailyupdates.common.mongo.CollectionSetup;
import com.dailyupdates.common.mongo.CommonMongoAutoConfiguration;
import com.dailyupdates.common.mongo.MongoTransactions;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import tools.jackson.databind.json.JsonMapper;

@AutoConfiguration(after = {CommonMongoAutoConfiguration.class, DataMongoAutoConfiguration.class,
        JacksonAutoConfiguration.class})
@Import(ProblemHandler.class)
public class CommonWebAutoConfiguration {

    @Bean
    Idempotency idempotency(MongoTemplate mongo, MongoTransactions transactions, JsonMapper json, Clock clock) {
        return new Idempotency(mongo, transactions, json, clock);
    }

    @Bean
    OpenAPI openApi(@Value("${spring.application.name}") String service) {
        return new OpenAPI()
                .info(new Info().title(service).version("v1"))
                .addServersItem(new Server().url("/").description("The gateway that shows this page"))
                .components(new Components().addSecuritySchemes("accessToken",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .addSecurityItem(new SecurityRequirement().addList("accessToken"));
    }

    @Bean
    ApiDocs apiDocs() {
        return new ApiDocs();
    }

    @Bean
    InitializingBean idempotencyCollection(CollectionSetup setup) {
        return () -> setup.collection("idempotencyKeys", List.of("requestHash", "response", "createdAt"),
                CollectionSetup.expireAfter("createdAt", Duration.ofDays(3)));
    }
}
