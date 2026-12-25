package com.dailyupdates.notification.application;

import java.util.Map;

public interface PushSender {

    /** @throws UnknownDeviceException if the app was removed from the phone */
    void send(String token, String title, String body, Map<String, String> data);

    class UnknownDeviceException extends RuntimeException {
    }

    /** The message itself was refused, so sending it again won't help. */
    class RefusedException extends RuntimeException {
        public RefusedException(String reason) {
            super(reason);
        }
    }
}
