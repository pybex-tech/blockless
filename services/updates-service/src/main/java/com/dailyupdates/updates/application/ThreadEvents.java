package com.dailyupdates.updates.application;

import com.dailyupdates.common.events.Outbox;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.ThreadEntry;
import com.dailyupdates.updates.domain.Entry;
import org.springframework.stereotype.Component;

@Component
class ThreadEvents {

    private final Outbox outbox;

    ThreadEvents(Outbox outbox) {
        this.outbox = outbox;
    }

    void posted(Entry entry) {
        String type = entry.kind() == Entry.Kind.UPDATE ? "UPDATE_POSTED" : "COMMENT_ADDED";
        publish(type, entry, entry.text(), entry.personId());
    }

    void deleted(Entry comment, String actorId) {
        publish("COMMENT_DELETED", comment, null, actorId);
    }

    private void publish(String type, Entry entry, String text, String actorId) {
        outbox.publish(Topics.THREAD, entry.taskId(), type, entry.organisationId(), actorId,
                new ThreadEntry(entry.id(), entry.taskId(), entry.projectId(),
                        entry.status() == null ? null : entry.status().name(), entry.workDate(), entry.writtenAt(),
                        text, entry.fileIds()));
    }
}
