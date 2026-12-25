package com.dailyupdates.notification.infrastructure;

import java.io.FileInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

import com.dailyupdates.notification.application.PushSender;
import com.google.auth.oauth2.GoogleCredentials;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.web.client.RestClient;

@Configuration
class PushConfiguration {

    private static final String SCOPE = "https://www.googleapis.com/auth/firebase.messaging";

    @Bean
    @ConditionalOnProperty(name = "app.push.provider", havingValue = "firebase")
    PushSender firebase(RestClient.Builder builder,
                        @Value("${app.push.firebase.url:https://fcm.googleapis.com}") String url,
                        @Value("${app.push.firebase.project-id}") String projectId,
                        @Value("${app.push.firebase.credentials-file}") String credentialsFile) throws IOException {
        GoogleCredentials credentials = credentials(credentialsFile).createScoped(SCOPE);
        return new FirebasePushSender(builder, url, projectId, () -> {
            try {
                credentials.refreshIfExpired();
                return credentials.getAccessToken().getTokenValue();
            } catch (IOException e) {
                throw new UncheckedIOException("Could not sign in to Google", e);
            }
        });
    }

    @Bean
    @Profile("local")
    @ConditionalOnProperty(name = "app.push.provider", havingValue = "log")
    PushSender logPush() {
        return new LogPushSender();
    }

    private static GoogleCredentials credentials(String file) throws IOException {
        if (file.isBlank()) {
            return GoogleCredentials.getApplicationDefault();
        }
        try (var in = new FileInputStream(file)) {
            return GoogleCredentials.fromStream(in);
        }
    }
}
