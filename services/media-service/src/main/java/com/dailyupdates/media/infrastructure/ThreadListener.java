package com.dailyupdates.media.infrastructure;

import com.dailyupdates.common.events.EventInbox;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.ThreadEntry;
import com.dailyupdates.media.application.FileService;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
class ThreadListener {

    private final EventInbox inbox;
    private final FileService files;

    ThreadListener(EventInbox inbox, FileService files) {
        this.inbox = inbox;
        this.files = files;
    }

    @KafkaListener(topics = Topics.THREAD)
    void onThread(ConsumerRecord<String, String> message) {
        inbox.handle(message, event -> {
            if (event.type().equals("COMMENT_DELETED")) {
                ThreadEntry comment = inbox.data(event, ThreadEntry.class);
                if (comment.fileIds() != null && !comment.fileIds().isEmpty()) {
                    files.deleteAttached(event.organisationId(), comment.fileIds());
                }
            }
        });
    }
}
