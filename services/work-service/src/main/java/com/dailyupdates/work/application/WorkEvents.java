package com.dailyupdates.work.application;

import com.dailyupdates.common.events.Outbox;
import com.dailyupdates.common.events.Topics;
import com.dailyupdates.common.events.contract.ProjectSnapshot;
import com.dailyupdates.common.events.contract.TaskSnapshot;
import com.dailyupdates.work.domain.Project;
import com.dailyupdates.work.domain.Task;
import org.springframework.stereotype.Component;

@Component
class WorkEvents {

    private final Outbox outbox;

    WorkEvents(Outbox outbox) {
        this.outbox = outbox;
    }

    void project(String type, Project project, String actorId) {
        outbox.publish(Topics.PROJECT, project.id(), type, project.organisationId(), actorId,
                new ProjectSnapshot(project.id(), project.name(), project.managerId(), project.status().name(),
                        project.memberIds(), project.version()));
    }

    void task(String type, Task task, String actorId) {
        task(type, task, null, actorId);
    }

    void task(String type, Task task, String previousAssigneeId, String actorId) {
        outbox.publish(Topics.TASK, task.id(), type, task.organisationId(), actorId,
                new TaskSnapshot(task.id(), task.projectId(), task.name(), task.creatorId(), task.assigneeId(),
                        previousAssigneeId, task.dueDate(), task.status().name(), task.version()));
    }
}
