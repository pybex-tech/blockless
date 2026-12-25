package com.dailyupdates.people.infrastructure;

import java.util.List;

import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.mongo.CollectionSetup;
import com.dailyupdates.common.security.TextCipher;
import com.dailyupdates.people.application.OrganisationService;
import com.dailyupdates.people.application.PeopleKeys;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.kafka.core.KafkaAdmin.NewTopics;

import static com.dailyupdates.common.mongo.CollectionSetup.ascending;

@Configuration
class PeopleConfiguration {

    @Bean
    TextCipher textCipher(PeopleKeys keys) {
        return new TextCipher(keys.encryptionKey(), keys.hashKey());
    }

    @Bean
    InitializingBean peopleCollections(CollectionSetup setup) {
        return () -> setup
                .collection("organisations", List.of("name", "timeZone", "workingDays", "workStartsAt", "workEndsAt"))
                .collection("people",
                        List.of("organisationId", "name", "nameLower", "phoneEncrypted", "role", "status"),
                        ascending("phoneHash").unique().partial(PartialIndexFilter.of(Criteria.where("phoneHash").exists(true))),
                        ascending("organisationId", "workEmailHash").unique()
                                .partial(PartialIndexFilter.of(Criteria.where("workEmailHash").exists(true))),
                        ascending("organisationId", "managerId", "nameLower"),
                        ascending("organisationId", "nameLower"))
                .collection("projectCopies", List.of("organisationId", "status", "version"),
                        ascending("memberIds"), ascending("managerId"));
    }

    @Bean
    NewTopics topics(@Value("${app.kafka.replicas}") int replicas) {
        return new NewTopics(
                Topics.latestPerKey(Topics.PERSON, replicas),
                Topics.latestPerKey(Topics.ORGANISATION, replicas),
                Topics.deadLetters("people-service", Topics.PROJECT, replicas));
    }

    @Bean
    ApplicationRunner firstOrganisation(OrganisationService organisations,
                                        @Value("${app.first-organisation.name}") String name,
                                        @Value("${app.first-organisation.admin-name}") String adminName,
                                        @Value("${app.first-organisation.admin-phone}") String adminPhone) {
        return arguments -> {
            if (!name.isBlank() && !adminName.isBlank() && !adminPhone.isBlank()) {
                organisations.createFirst(name, adminName, adminPhone);
            }
        };
    }
}
