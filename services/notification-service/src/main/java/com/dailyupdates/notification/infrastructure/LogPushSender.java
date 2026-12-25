package com.dailyupdates.notification.infrastructure;

import java.util.Map;

import com.dailyupdates.notification.application.PushSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Prints push messages instead of sending them. Created only in the local profile. */
class LogPushSender implements PushSender {

    private static final Logger log = LoggerFactory.getLogger(LogPushSender.class);

    @Override
    public void send(String token, String title, String body, Map<String, String> data) {
        log.info("Push to {}: {} | {}", token, title, body);
    }
}
