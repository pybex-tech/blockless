package com.dailyupdates.common.clients;

import java.time.Clock;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.restclient.autoconfigure.RestClientAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Profile;
import org.springframework.web.client.RestClient;

/** A service gets only what it has settings for. */
@AutoConfiguration(after = RestClientAutoConfiguration.class)
public class ClientsAutoConfiguration {

    @Bean
    @ConditionalOnProperty("app.service-tokens.url")
    ServiceTokens serviceTokens(RestClient.Builder builder, Clock clock,
                                @Value("${spring.application.name}") String service,
                                @Value("${app.service-tokens.url}") String url,
                                @Value("${app.service-tokens.secret}") String secret) {
        return new IdentityServiceTokens(builder, url, service, secret, clock);
    }

    @Bean
    @ConditionalOnProperty(name = "app.sms.provider", havingValue = "msg91")
    SmsSender msg91(RestClient.Builder builder,
                    @Value("${app.sms.msg91.url:https://control.msg91.com}") String url,
                    @Value("${app.sms.msg91.auth-key}") String authKey) {
        return new Msg91SmsSender(builder, url, authKey);
    }

    @Bean
    @Profile("local")
    @ConditionalOnProperty(name = "app.sms.provider", havingValue = "log")
    SmsSender logSms() {
        return new LogSmsSender();
    }
}
