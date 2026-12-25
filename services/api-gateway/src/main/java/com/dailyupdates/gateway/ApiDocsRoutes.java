package com.dailyupdates.gateway;

import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** Lets the Swagger page read each service's API description, for example /docs/people from people-service. */
@Configuration
@ConditionalOnProperty("app.show-api-docs")
class ApiDocsRoutes {

    private static final List<String> SERVICES = List.of("identity", "people", "work", "updates", "media", "notification", "dashboard",
            "location", "calendar");

    @Bean
    RouteLocator apiDocs(RouteLocatorBuilder builder, Environment environment) {
        var routes = builder.routes();
        SERVICES.forEach(name -> routes.route("docs-" + name, route -> route.path("/docs/" + name)
                .filters(filters -> filters.setPath("/v3/api-docs")).uri(environment.getRequiredProperty(name.toUpperCase() + "_URL"))));
        return routes.build();
    }
}
