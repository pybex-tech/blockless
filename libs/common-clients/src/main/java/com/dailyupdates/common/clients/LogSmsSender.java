package com.dailyupdates.common.clients;

import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Prints messages instead of sending them. Created only in the local profile, so it cannot leak codes in production. */
class LogSmsSender implements SmsSender {

    private static final Logger log = LoggerFactory.getLogger(LogSmsSender.class);

    @Override
    public void send(String phone, String templateId, Map<String, String> variables) {
        log.info("SMS \"{}\" to {}: {}", templateId, phone, variables);
    }
}
