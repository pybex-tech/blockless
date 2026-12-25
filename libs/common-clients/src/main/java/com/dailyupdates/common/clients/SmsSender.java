package com.dailyupdates.common.clients;

import java.util.Map;

public interface SmsSender {

    /**
     * @param templateId the message's ID at the SMS provider. Indian operators only deliver approved templates
     * @param variables  what to fill in
     */
    void send(String phone, String templateId, Map<String, String> variables);
}
