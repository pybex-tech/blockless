package com.dailyupdates.work.application;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.dailyupdates.common.mongo.Ids;
import com.dailyupdates.common.mongo.MongoTransactions;
import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.security.Permissions;
import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.common.web.Cursor;
import com.dailyupdates.common.web.Idempotency;
import com.dailyupdates.common.web.IfMatch;
import com.dailyupdates.common.web.Page;
import com.dailyupdates.work.domain.PersonCopy;
import com.dailyupdates.work.domain.Project;
import com.dailyupdates.work.domain.Task;
import com.dailyupdates.work.domain.Task.Status;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

@Service
public class TaskService {

    public record NewTask(String projectId, String name, String details, String assigneeId, LocalDate dueDate) {
    }

    public record Filter(String assigneeId, String projectId, Status status, LocalDate dueBefore) {
    }

    public record Named(String id, String name) {
    }

    public record View(String id, String name, String details, Named project, Named assignee, Named creator,
                       Status status, LocalDate dueDate, int commentCount, boolean updatedToday, long version) {
    }

    public record Summary(long total, long needUpdateToday) {
    }

    public record TaskPage(List<View> items, Summary summary, String nextCursor) {
    }

    private final MongoTemplate mongo;
    private final MongoTransactions transactions;
    private final Idempotency idempotency;
    private final Directory directory;
    private final WorkEvents events;
    private final Clock clock;

    TaskService(MongoTemplate mongo, MongoTransactions transactions, Idempotency idempotency, Directory directory,
                WorkEvents events, Clock clock) {
        this.mongo = mongo;
        this.transactions = transactions;
        this.idempotency = idempotency;
        this.directory = directory;
        this.events = events;
        this.clock = clock;
    }

    /** With no status filter, tasks finished before today and cancelled ones are left out. */
    public TaskPage list(CurrentPerson me, Filter filter, String cursor, int limit) {
        LocalDate today = directory.today(me.organisationId());
        Query projects = new Query(directory.visibleProjects(me));
        projects.fields().include("_id");
        List<String> visible = mongo.find(projects, org.bson.Document.class, "projects").stream()
                .map(project -> project.getString("_id"))
                .filter(id -> filter.projectId() == null || filter.projectId().equals(id)).toList();

        Criteria criteria = Criteria.where("organisationId").is(me.organisationId()).and("projectId").in(visible);
        if (filter.assigneeId() != null) {
            criteria.and("assigneeId").is("me".equals(filter.assigneeId()) ? me.id() : filter.assigneeId());
        }
        if (filter.dueBefore() != null) {
            criteria.and("dueDate").lt(filter.dueBefore());
        }
        if (filter.status() != null) {
            criteria.and("status").is(filter.status());
        } else {
            criteria.orOperator(Criteria.where("status").in(ProjectService.OPEN),
                    Criteria.where("status").is(Status.COMPLETED).and("lastUpdateDate").gte(today));
        }
        Criteria page = cursor == null ? criteria
                : new Criteria().andOperator(criteria, Cursor.decode(cursor).after("dueDate"));
        Page<View> tasks = Page.of(
                mongo.find(new Query(page).with(Sort.by("dueDate", "_id")).limit(limit + 1), Task.class), limit,
                task -> new Cursor(task.dueDate().toString(), task.id()), found -> views(found, today));
        long total = mongo.count(new Query(criteria), Task.class);
        long needUpdate = mongo.count(new Query(new Criteria().andOperator(criteria,
                Criteria.where("status").in(ProjectService.OPEN), Criteria.where("lastUpdateDate").ne(today))), Task.class);
        return new TaskPage(tasks.items(), new Summary(total, needUpdate), tasks.nextCursor());
    }

    public View get(CurrentPerson me, String taskId) {
        return view(find(me, taskId), me);
    }

    public View create(CurrentPerson me, String idempotencyKey, NewTask request) {
        return idempotency.once(me, "create-task", idempotencyKey, request, View.class, () -> {
            Project project = directory.project(me, request.projectId());
            requireMayAssign(me, project);
            requireOnProject(project, request.assigneeId());
            requireNotPast(me, request.dueDate());
            Task task = mongo.insert(new Task(Ids.next(), me.organisationId(), project.id(), request.name().strip(),
                    request.details(), me.id(), request.assigneeId(), request.dueDate(), Status.PENDING, 0, null, null,
                    clock.instant(), 0, 1));
            events.task("TASK_CREATED", task, me.id());
            return view(task, me);
        });
    }

    public View edit(CurrentPerson me, String taskId, String ifMatch, String name, String details, LocalDate dueDate) {
        return transactions.run(() -> {
            Task task = find(me, taskId);
            requireMayEdit(me, task);
            IfMatch.check(ifMatch, task.version());
            requireNotCancelled(task);
            boolean newDate = dueDate != null && !dueDate.equals(task.dueDate());
            if (newDate) {
                requireNotPast(me, dueDate);
            }
            Task saved = mongo.save(task.edited(name == null ? task.name() : name.strip(),
                    details == null ? task.details() : details, dueDate == null ? task.dueDate() : dueDate));
            events.task(newDate ? "TASK_DUE_DATE_CHANGED" : "TASK_CHANGED", saved, me.id());
            return view(saved, me);
        });
    }

    /** Anyone on the project can hand a task to anyone else on it. */
    public View reassign(CurrentPerson me, String taskId, String ifMatch, String assigneeId) {
        return transactions.run(() -> {
            Task task = find(me, taskId);
            Project project = directory.project(me, task.projectId());
            requireMayAssign(me, project);
            IfMatch.check(ifMatch, task.version());
            if (!task.status().isOpen()) {
                throw ApiException.conflict("TASK_CLOSED", "Finished and cancelled tasks cannot be reassigned");
            }
            requireOnProject(project, assigneeId);
            if (assigneeId.equals(task.assigneeId())) {
                return view(task, me);
            }
            Task saved = mongo.save(task.assignedTo(assigneeId));
            events.task("TASK_ASSIGNED", saved, task.assigneeId(), me.id());
            return view(saved, me);
        });
    }

    public void cancel(CurrentPerson me, String taskId) {
        transactions.run(() -> {
            Task task = find(me, taskId);
            requireMayEdit(me, task);
            if (task.status() != Status.CANCELLED) {
                events.task("TASK_CANCELLED", mongo.save(task.cancelled()), me.id());
            }
        });
    }

    /** Applies a posted update. One written before the latest is ignored. Must run inside a transaction. */
    public void applyUpdate(Task task, Status status, LocalDate workDate, Instant writtenAt, String actorId) {
        if (task.status() == Status.CANCELLED
                || (task.lastUpdateAt() != null && !writtenAt.isAfter(task.lastUpdateAt()))) {
            return;
        }
        events.task("TASK_CHANGED", mongo.save(task.updated(status, workDate, writtenAt)), actorId);
    }

    // Rules

    private Task find(CurrentPerson me, String taskId) {
        Task task = mongo.findById(taskId, Task.class);
        if (task == null || !task.organisationId().equals(me.organisationId())) {
            throw ApiException.notFound("Task");
        }
        try {
            directory.project(me, task.projectId());
        } catch (ApiException e) {
            throw ApiException.notFound("Task");
        }
        return task;
    }

    private void requireMayAssign(CurrentPerson me, Project project) {
        if (!Permissions.canAssignTasks(me, directory.link(me, project))) {
            throw ApiException.notAllowed("NOT_PROJECT_MEMBER", "You are not on this project");
        }
        ProjectService.requireActive(project);
    }

    private void requireOnProject(Project project, String assigneeId) {
        directory.person(project.organisationId(), assigneeId);
        if (!project.includes(assigneeId)) {
            throw ApiException.conflict("ASSIGNEE_NOT_ON_PROJECT", "This person is not on the project");
        }
    }

    private void requireMayEdit(CurrentPerson me, Task task) {
        Project project = directory.project(me, task.projectId());
        if (!Permissions.canEditTask(me, directory.link(me, project), task.creatorId())) {
            throw ApiException.notAllowed("NOT_YOUR_TASK", "Only the person who created this task, a manager or an admin can change it");
        }
    }

    private void requireNotPast(CurrentPerson me, LocalDate dueDate) {
        if (dueDate.isBefore(directory.today(me.organisationId()))) {
            throw ApiException.invalid("DUE_DATE_PAST", "The due date has already passed");
        }
    }

    private static void requireNotCancelled(Task task) {
        if (task.status() == Status.CANCELLED) {
            throw ApiException.conflict("TASK_CLOSED", "This task was cancelled");
        }
    }

    // Views

    private View view(Task task, CurrentPerson me) {
        return views(List.of(task), directory.today(me.organisationId())).getFirst();
    }

    private List<View> views(List<Task> tasks, LocalDate today) {
        Map<String, String> projectNames = mongo.find(Query.query(Criteria.where("_id")
                        .in(tasks.stream().map(Task::projectId).distinct().toList())), Project.class).stream()
                .collect(Collectors.toMap(Project::id, Project::name));
        Map<String, PersonCopy> people = directory.people(tasks.stream()
                .flatMap(task -> Stream.of(task.assigneeId(), task.creatorId())).distinct().toList());
        Function<String, Named> person = id -> new Named(id, people.containsKey(id) ? people.get(id).name() : null);
        return tasks.stream().map(task -> new View(task.id(), task.name(), task.details(),
                new Named(task.projectId(), projectNames.get(task.projectId())), person.apply(task.assigneeId()),
                person.apply(task.creatorId()), task.status(), task.dueDate(), task.commentCount(),
                today.equals(task.lastUpdateDate()), task.version())).toList();
    }
}
