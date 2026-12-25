package com.dailyupdates.location.infrastructure;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import com.dailyupdates.common.mongo.CollectionSetup;
import com.dailyupdates.location.application.AreaNames;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.data.mongodb.core.CollectionOptions;
import org.springframework.data.mongodb.core.CollectionOptions.TimeSeriesOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.timeseries.Granularity;
import org.springframework.web.client.RestClient;

import static com.dailyupdates.common.mongo.CollectionSetup.ascending;
import static com.dailyupdates.common.mongo.CollectionSetup.expireAfter;

@Configuration
class LocationConfiguration {

    private static final Duration KEEP_HISTORY = Duration.ofDays(30);
    private static final Duration KEEP_ACCESS_LOG = Duration.ofDays(365);

    @Bean
    InitializingBean locationCollections(CollectionSetup setup, MongoTemplate mongo) {
        return () -> {
            setup.collection("sharingStates", List.of("organisationId", "on", "changedAt", "consent", "consentTextVersion", "consentAt"))
                    .collection("consentRecords", List.of("organisationId", "personId", "choice", "textVersion", "at"), ascending("personId", "at"))
                    .collection("accessLogs", List.of("organisationId", "viewerId", "personIds", "views", "firstAt", "lastAt"),
                            ascending("personIds", "lastAt"), expireAfter("lastAt", KEEP_ACCESS_LOG));
            if (!mongo.collectionExists("positions")) {
                try {
                    mongo.createCollection("positions", CollectionOptions.empty().timeSeries(TimeSeriesOptions.timeSeries("recordedAt")
                            .metaField("personId").granularity(Granularity.MINUTES).expireAfter(KEEP_HISTORY)));
                } catch (RuntimeException e) {
                    if (!mongo.collectionExists("positions")) { // another copy of the service may have just created it
                        throw e;
                    }
                }
            }
        };
    }

    @Bean
    @ConditionalOnProperty(name = "app.area-names.provider", havingValue = "google")
    AreaNames googleAreaNames(RestClient.Builder builder,
                              @Value("${app.area-names.google.url:https://geocode.googleapis.com}") String url,
                              @Value("${app.area-names.google.key}") String key) {
        return new GoogleAreaNames(builder, url, key);
    }

    /** So the app can be tried without a Google account. */
    @Bean
    @Profile("local")
    @ConditionalOnProperty(name = "app.area-names.provider", havingValue = "made-up")
    AreaNames madeUpAreaNames() {
        return (lat, lng) -> Optional.of(new AreaNames.Area("Shivajinagar", "Pune"));
    }
}
