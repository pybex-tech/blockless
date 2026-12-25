package com.dailyupdates.calendar.application;

import com.dailyupdates.calendar.application.Microsoft.MicrosoftException;
import com.dailyupdates.calendar.application.Microsoft.MicrosoftException.Kind;
import com.dailyupdates.calendar.domain.Connection;
import com.dailyupdates.calendar.domain.PersonDays;
import com.dailyupdates.common.web.ApiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** Sends alerts to Microsoft Teams for notification-service. */
@Service
public class TeamsAlerts {

    private static final Logger log = LoggerFactory.getLogger(TeamsAlerts.class);

    private final MongoTemplate mongo;
    private final Microsoft microsoft;
    private final MicrosoftProperties properties;

    TeamsAlerts(MongoTemplate mongo, Microsoft microsoft, MicrosoftProperties properties) {
        this.mongo = mongo;
        this.microsoft = microsoft;
        this.properties = properties;
    }

    /** Answers 404 if this person can't be reached in Teams, and 503 if trying again later may help. */
    public void send(String personId, String title, String body) {
        PersonDays person = mongo.findById(personId, PersonDays.class);
        Connection connection = person == null ? null : mongo.findById(person.organisationId(), Connection.class);
        if (!properties.hasTeamsApp() || connection == null || person.microsoftId() == null) {
            throw ApiException.notFound("Teams account");
        }
        try {
            microsoft.alert(connection.tenantId(), person.microsoftId(), title, body);
        } catch (MicrosoftException e) {
            if (e.kind() == Kind.NOT_ANSWERING) {
                throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "TRY_AGAIN_LATER", "Microsoft is not answering");
            }
            log.info("Teams did not take an alert for {}: {}", personId, e.getMessage()); // usually they don't have our Teams app
            throw ApiException.notFound("Teams account");
        }
    }
}
