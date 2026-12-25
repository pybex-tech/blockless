package com.dailyupdates.updates.application;

import com.dailyupdates.common.directory.Directory;
import com.dailyupdates.common.directory.ProjectCopy;
import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.updates.domain.TaskCopy;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

@Component
class Tasks {

    private final MongoTemplate mongo;
    private final Directory directory;

    Tasks(MongoTemplate mongo, Directory directory) {
        this.mongo = mongo;
        this.directory = directory;
    }

    /** The task, or 404 if its project is hidden from this person. */
    TaskCopy visible(CurrentPerson me, String taskId) {
        TaskCopy task = mongo.findById(taskId, TaskCopy.class);
        if (task == null) {
            throw ApiException.notFound("Task");
        }
        project(me, task);
        return task;
    }

    /** The same, but also refuses archived projects. */
    TaskCopy writable(CurrentPerson me, String taskId) {
        TaskCopy task = visible(me, taskId);
        if (project(me, task).isArchived()) {
            throw ApiException.conflict("PROJECT_ARCHIVED", "This project is archived");
        }
        return task;
    }

    private ProjectCopy project(CurrentPerson me, TaskCopy task) {
        try {
            return directory.project(me, task.projectId());
        } catch (ApiException e) {
            throw ApiException.notFound("Task");
        }
    }
}
