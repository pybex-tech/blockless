package com.dailyupdates.gateway;

import java.net.InetSocketAddress;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.ratelimit.KeyResolver;
import org.springframework.cloud.gateway.support.ipresolver.RemoteAddressResolver;
import org.springframework.cloud.gateway.support.ipresolver.XForwardedRemoteAddressResolver;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import reactor.core.publisher.Mono;

@Configuration
class RateLimitKeys {

    @Bean
    @Primary
    KeyResolver byPerson() {
        return exchange -> exchange.getPrincipal().map(person -> "person:" + person.getName());
    }

    /** Believes X-Forwarded-For only as far as our own proxies, since anyone can send that header. */
    @Bean
    KeyResolver byIpAddress(@Value("${app.trusted-proxies}") int trustedProxies) {
        RemoteAddressResolver resolver = trustedProxies > 0
                ? XForwardedRemoteAddressResolver.maxTrustedIndex(trustedProxies)
                : new RemoteAddressResolver() { };
        return exchange -> {
            InetSocketAddress address = resolver.resolve(exchange);
            return Mono.just("ip:" + (address == null ? "unknown" : address.getAddress().getHostAddress()));
        };
    }
}
