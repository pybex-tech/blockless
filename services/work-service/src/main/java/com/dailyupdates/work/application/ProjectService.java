package com.dailyupdates.work.application;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.dailyupdates.common.mongo.Ids;
import com.dailyupdates.common.mongo.MongoTransactions;
import com.dailyupdates.common.mongo.NameSearch;
import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.security.Permissions;
import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.common.web.Cursor;
import com.dailyupdates.common.web.Idempotency;
import com.dailyupdates.common.web.IfMatch;
import com.dailyupdates.common.web.Page;
import com.dailyupdates.work.domain.PersonCopy;
import com.dailyupdates.work.domain.Project;
import com.dailyupdates.work.domain.Project.Member;
import com.dailyupdates.work.domain.Project.Status;
import com.dailyupdates.work.domain.ProjectDay;
import com.dailyupdates.work.domain.Task;
import org.bson.Document;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

@Service
public class ProjectService {

    static final Set<Task.Status> OPEN = Set.of(Task.Status.PENDING, Task.Status.ON_TRACK, Task.Status.BLOCKED);

    public record NewProject(String name, String description, String managerId, List<String> memberIds) {
    }

    public record Created(String id, long version) {
    }

    public record PersonName(String id, String name) {
    }

    public record Summary(String id, String name, Status status, String managerId, List<PersonName> members,
                          int openTasks, int myOpenTasks, int updatesToday, long version) {
    }

    public record Details(String id, String name, String description, Status status, PersonName manager,
                          int memberCount, long version) {
    }

    public record MemberView(String id, String name, String role, boolean projectManager) {
    }

    private final MongoTemplate mongo;
    private final MongoTransactions transactions;
    private final Idempotency idempotency;
    private final Directory directory;
    private final WorkEvents events;
    private final Clock clock;

    ProjectService(MongoTemplate mongo, MongoTransactions transactions, Idempotency idempotency, Directory directory,
                   WorkEvents events, Clock clock) {
        this.mongo = mongo;
        this.transactions = transactions;
        this.idempotency = idempotency;
        this.directory = directory;
        this.events = events;
        this.clock = clock;
    }

    public Page<Summary> list(CurrentPerson me, String search, Status status, String cursor, int limit) {
        Criteria criteria = Criteria.where("status").is(status);
        if (search != null && !search.isBlank()) {
            criteria.and("nameLower").regex(NameSearch.startsWith(search));
        }
        Stream<Criteria> all = Stream.of(directory.visibleProjects(me), criteria);
        if (cursor != null) {
            all = Stream.concat(all, Stream.of(Cursor.decode(cursor).after("nameLower")));
        }
        Query query = new Query(new Criteria().andOperator(all.toList()))
                .with(Sort.by("nameLower", "_id")).limit(limit + 1);
        return Page.of(mongo.find(query, Project.class), limit,
                project -> new Cursor(project.nameLower(), project.id()), projects -> summaries(me, projects));
    }

    public Details get(CurrentPerson me, String projectId) {
        return details(directory.project(me, projectId));
    }

    public Created create(CurrentPerson me, String idempotencyKey, NewProject request) {
        return idempotency.once(me, "create-project", idempotencyKey, request, Created.class, () -> {
            if (!Permissions.canCreateProject(me, request.managerId())) {
                throw ApiException.notAllowed("CANNOT_CREATE_PROJECT", me.isManager()
                        ? "Managers can only create projects they manage" : "Only managers and admins can create projects");
            }
            requireProjectManager(me, request.managerId());
            Instant now = clock.instant();
            List<Member> members = (request.memberIds() == null ? List.<String>of() : request.memberIds()).stream().distinct()
                    .peek(personId -> requireMayAdd(me, personId))
                    .map(personId -> new Member(personId, now)).toList();
            String name = request.name().strip();
            Project project = mongo.insert(new Project(Ids.next(), me.organisationId(), name, NameSearch.normalise(name),
                    request.description(), request.managerId(), Status.ACTIVE, members, now, 0, 1));
            events.project("PROJECT_CREATED", project, me.id());
            return new Created(project.id(), project.version());
        });
    }

    public Details change(CurrentPerson me, String projectId, String ifMatch, String name, String description,
                          String managerId, Status status) {
        return transactions.run(() -> {
            Project project = editable(me, projectId);
            IfMatch.check(ifMatch, project.version());
            if (managerId != null && !managerId.equals(project.managerId())) {
                if (!me.isAdmin()) {
                    throw ApiException.notAllowed("NOT_ALLOWED", "Only admins can change a project's manager");
                }
                requireProjectManager(me, managerId);
            }
            Project saved = mongo.save(project.changed(name == null ? project.name() : name.strip(),
                    description == null ? project.description() : description,
                    managerId == null ? project.managerId() : managerId,
                    status == null ? project.status() : status));
            boolean archived = project.status() == Status.ACTIVE && saved.status() == Status.ARCHIVED;
            events.project(archived ? "PROJECT_ARCHIVED" : "PROJECT_CHANGED", saved, me.id());
            return details(saved);
        });
    }

    /** Everyone who can be given a task in this project. */
    public List<MemberView> members(CurrentPerson me, String projectId) {
        Project project = directory.project(me, projectId);
        List<String> ids = Stream.concat(Stream.of(project.managerId()), project.memberIds().stream()).distinct().toList();
        Map<String, PersonCopy> people = directory.people(ids);
        return ids.stream().map(people::get).filter(person -> person != null && person.canWork())
                .map(person -> new MemberView(person.id(), person.name(), person.role(), person.id().equals(project.managerId())))
                .toList();
    }

    public void addMember(CurrentPerson me, String projectId, String personId) {
        transactions.run(() -> {
            Project project = editable(me, projectId);
            requireActive(project);
            requireMayAdd(me, personId);
            if (!project.hasMember(personId)) {
                events.project("MEMBERS_CHANGED", mongo.save(project.with(personId, clock.instant())), me.id());
            }
        });
    }

    public void removeMember(CurrentPerson me, String projectId, String personId) {
        transactions.run(() -> {
            Project project = editable(me, projectId);
            if (!project.hasMember(personId)) {
                return;
            }
            if (!personId.equals(project.managerId()) && mongo.exists(Query.query(Criteria.where("organisationId").is(me.organisationId())
                    .and("projectId").is(projectId).and("assigneeId").is(personId).and("status").in(OPEN)), Task.class)) {
                throw ApiException.conflict("HAS_OPEN_TASKS", "Give their open tasks to someone else first");
            }
            events.project("MEMBERS_CHANGED", mongo.save(project.without(personId)), me.id());
        });
    }

    /** Adds a new person to the projects chosen when they were invited. Must run inside a transaction. */
    public void addToStartingProjects(String organisationId, String personId, List<String> projectIds, String actorId) {
        for (String projectId : projectIds) {
            Project project = mongo.findById(projectId, Project.class);
            if (project != null && project.organisationId().equals(organisationId) && project.status() == Status.ACTIVE
                    && !project.hasMember(personId)) {
                events.project("MEMBERS_CHANGED", mongo.save(project.with(personId, clock.instant())), actorId);
            }
        }
    }

    // Rules

    static void requireActive(Project project) {
        if (project.status() != Status.ACTIVE) {
            throw ApiException.conflict("PROJECT_ARCHIVED", "This project is archived");
        }
    }

    private Project editable(CurrentPerson me, String projectId) {
        Project project = directory.project(me, projectId);
        if (!Permissions.canEditProject(me, directory.link(me, project))) {
            throw ApiException.notAllowed("NOT_YOUR_PROJECT", "Only the project's manager or an admin can do this");
        }
        return project;
    }

    private void requireProjectManager(CurrentPerson me, String managerId) {
        // The person creating it may have joined seconds ago, before their details arrived from Kafka
        if (!managerId.equals(me.id()) && !directory.person(me.organisationId(), managerId).canManageProjects()) {
            throw ApiException.conflict("NOT_A_MANAGER", "A project's manager must be a manager or an admin");
        }
    }

    private void requireMayAdd(CurrentPerson me, String personId) {
        PersonCopy person = directory.person(me.organisationId(), personId);
        if (!Permissions.canAddToProject(me, person.id(), person.managerId())) {
            throw ApiException.notAllowed("NOT_YOUR_TEAM", "You can only add people from your own team");
        }
    }

    // Views

    private Details details(Project project) {
        PersonCopy manager = mongo.findById(project.managerId(), PersonCopy.class);
        return new Details(project.id(), project.name(), project.description(), project.status(),
                new PersonName(project.managerId(), manager == null ? null : manager.name()),
                project.members().size(), project.version());
    }

    private List<Summary> summaries(CurrentPerson me, List<Project> projects) {
        List<String> ids = projects.stream().map(Project::id).toList();
        LocalDate today = directory.today(me.organisationId());
        Map<String, Integer> open = countOpenTasks(me, ids, null);
        Map<String, Integer> mine = countOpenTasks(me, ids, me.id());
        Map<String, Integer> updates = mongo.find(Query.query(Criteria.where("_id")
                        .in(ids.stream().map(id -> ProjectDay.id(id, today)).toList())), ProjectDay.class).stream()
                .collect(Collectors.toMap(ProjectDay::projectId, ProjectDay::updates));
        Map<String, PersonCopy> people = directory.people(projects.stream().flatMap(p -> p.memberIds().stream()).distinct().toList());
        return projects.stream().map(project -> new Summary(project.id(), project.name(), project.status(), project.managerId(),
                project.memberIds().stream().map(people::get).filter(person -> person != null && person.canWork())
                        .map(person -> new PersonName(person.id(), person.name())).toList(),
                open.getOrDefault(project.id(), 0), mine.getOrDefault(project.id(), 0),
                updates.getOrDefault(project.id(), 0), project.version())).toList();
    }

    private Map<String, Integer> countOpenTasks(CurrentPerson me, Collection<String> projectIds, String assigneeId) {
        Criteria criteria = Criteria.where("organisationId").is(me.organisationId())
                .and("projectId").in(projectIds).and("status").in(OPEN);
        if (assigneeId != null) {
            criteria.and("assigneeId").is(assigneeId);
        }
        return mongo.aggregate(Aggregation.newAggregation(Aggregation.match(criteria),
                        Aggregation.group("projectId").count().as("count")), Task.class, Document.class)
                .getMappedResults().stream()
                .collect(Collectors.toMap(row -> row.getString("_id"), row -> row.getInteger("count")));
    }
}
