package com.dailyupdates.people.application;

import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

import com.dailyupdates.common.mongo.Ids;
import com.dailyupdates.common.mongo.MongoTransactions;
import com.dailyupdates.common.mongo.NameSearch;
import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.security.Permissions;
import com.dailyupdates.common.security.Role;
import com.dailyupdates.common.security.TextCipher;
import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.common.web.Cursor;
import com.dailyupdates.common.web.Idempotency;
import com.dailyupdates.common.web.IfMatch;
import com.dailyupdates.common.web.Page;
import com.dailyupdates.people.domain.Person;
import com.dailyupdates.people.domain.Person.Status;
import com.dailyupdates.people.domain.ProjectCopy;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Service;

@Service
public class PeopleService {

    public record NewPerson(String name, String phone, Role role, String managerId, List<String> projectIds,
                            String workEmail) {
    }

    public record Created(String id, Status status, long version) {
    }

    public record Summary(String id, String name, Role role, Status status, String managerId, int projectCount) {
    }

    /** @param workEmail the person's Microsoft 365 account. Null if they have none */
    public record Details(String id, String name, String phone, String workEmail, Role role, Status status, String managerId,
                          String managerName, long version) {
    }

    public record WorkEmail(String personId, String workEmail) {
    }

    private final MongoTemplate mongo;
    private final MongoTransactions transactions;
    private final Idempotency idempotency;
    private final PeopleEvents events;
    private final TextCipher cipher;
    private final Clock clock;

    PeopleService(MongoTemplate mongo, MongoTransactions transactions, Idempotency idempotency, PeopleEvents events,
                  TextCipher cipher, Clock clock) {
        this.mongo = mongo;
        this.transactions = transactions;
        this.idempotency = idempotency;
        this.events = events;
        this.cipher = cipher;
        this.clock = clock;
    }

    public Page<Summary> list(CurrentPerson me, String search, Role role, String managerId, String cursor, int limit) {
        if (!Permissions.canListPeople(me)) {
            throw ApiException.notAllowed("NOT_ALLOWED", "Only managers and admins can list people");
        }
        Criteria criteria = Criteria.where("organisationId").is(me.organisationId()).and("status").ne(Status.DEACTIVATED);
        String team = me.isAdmin() ? managerId : me.id();
        if (!me.isAdmin() && managerId != null && !managerId.equals(me.id())) {
            throw ApiException.notAllowed("NOT_YOUR_TEAM", "You can only list your own team");
        }
        if (team != null) {
            criteria.and("managerId").is(team);
        }
        if (role != null) {
            criteria.and("role").is(role);
        }
        if (search != null && !search.isBlank()) {
            criteria.and("nameLower").regex(NameSearch.startsWith(search));
        }
        Query query = new Query(cursor == null ? criteria
                : new Criteria().andOperator(criteria, Cursor.decode(cursor).after("nameLower")))
                .with(Sort.by("nameLower", "_id")).limit(limit + 1);
        return Page.of(mongo.find(query, Person.class), limit,
                person -> new Cursor(person.nameLower(), person.id()), this::summaries);
    }

    public Details get(CurrentPerson me, String personId) {
        Person person = find(me.organisationId(), personId);
        if (!Permissions.canSeePerson(me, person.id(), person.managerId())) {
            throw ApiException.notFound("Person");
        }
        return details(person);
    }

    public Created add(CurrentPerson me, String idempotencyKey, NewPerson request) {
        return idempotency.once(me, "add-person", idempotencyKey, request, Created.class, () -> {
            if (!Permissions.canAddPerson(me, request.role(), request.managerId())) {
                throw ApiException.notAllowed("CANNOT_ADD_PERSON", me.isManager()
                        ? "Managers can only add employees to their own team" : "Only managers and admins can add people");
            }
            requireManager(me.organisationId(), null, request.role(), request.managerId());
            List<String> projectIds = request.projectIds() == null ? List.of() : request.projectIds().stream().distinct().toList();
            requireProjects(me, projectIds);
            return created(insert(me.organisationId(), request, projectIds, me.id()));
        });
    }

    /** Saves the person and the event. Must run inside a transaction. */
    Person insert(String organisationId, NewPerson request, List<String> projectIds, String actorId) {
        String phoneHash = cipher.hash(request.phone());
        if (mongo.exists(Query.query(Criteria.where("phoneHash").is(phoneHash)), Person.class)) {
            throw ApiException.conflict("PHONE_IN_USE", "This phone number is already in use");
        }
        String name = request.name().strip();
        String workEmail = normalEmail(request.workEmail());
        requireFreeWorkEmail(organisationId, null, workEmail);
        Person person = mongo.insert(new Person(Ids.next(), organisationId, name, NameSearch.normalise(name),
                cipher.encrypt(request.phone()), phoneHash, request.role(), request.managerId(), Status.INVITED,
                projectIds, workEmail == null ? null : cipher.encrypt(workEmail), workEmail == null ? null : cipher.hash(workEmail),
                clock.instant(), 0, 1));
        events.person("PERSON_INVITED", person, actorId == null ? person.id() : actorId);
        return person;
    }

    /** What is null stays as it is. An empty work e-mail removes it. */
    public Details change(CurrentPerson me, String personId, String ifMatch, String name, Role role, String managerId,
                          String workEmail) {
        if (!Permissions.canChangePeople(me)) {
            throw ApiException.notAllowed("NOT_ALLOWED", "Only admins can change people");
        }
        return transactions.run(() -> {
            Person person = find(me.organisationId(), personId);
            IfMatch.check(ifMatch, person.version());
            requireNotDeactivated(person);
            Role newRole = role == null ? person.role() : role;
            String newManagerId = managerId == null ? person.managerId() : managerId;
            requireManager(me.organisationId(), personId, newRole, newManagerId);
            if (person.role() == Role.ADMIN && newRole != Role.ADMIN) {
                requireAnotherAdmin(person);
            }
            if (person.role().canManagePeople() && newRole == Role.EMPLOYEE) {
                requireManagesNothing(person);
            }
            Person changed = person.changed(name == null ? person.name() : name.strip(), newRole, newManagerId);
            if (workEmail != null) {
                String email = normalEmail(workEmail);
                requireFreeWorkEmail(me.organisationId(), personId, email);
                changed = email == null ? changed.withWorkEmail(null, null)
                        : changed.withWorkEmail(cipher.encrypt(email), cipher.hash(email));
            }
            Person saved = mongo.save(changed);
            events.person("PERSON_CHANGED", saved, me.id());
            return details(saved);
        });
    }

    /** Publishes the invitation again. notification-service sends the message. */
    public void inviteAgain(CurrentPerson me, String personId) {
        transactions.run(() -> {
            Person person = find(me.organisationId(), personId);
            if (!Permissions.canSeePerson(me, person.id(), person.managerId())) {
                throw ApiException.notFound("Person");
            }
            if (!Permissions.canResendInvite(me, person.managerId())) {
                throw ApiException.notAllowed("NOT_ALLOWED", "You cannot invite this person");
            }
            if (person.status() != Status.INVITED) {
                throw ApiException.conflict("ALREADY_JOINED", "This person has already joined or left");
            }
            events.person("PERSON_INVITED", person, me.id());
        });
    }

    public void deactivate(CurrentPerson me, String personId) {
        if (!Permissions.canChangePeople(me)) {
            throw ApiException.notAllowed("NOT_ALLOWED", "Only admins can deactivate people");
        }
        transactions.run(() -> {
            Person person = find(me.organisationId(), personId);
            if (person.status() == Status.DEACTIVATED) {
                return;
            }
            if (person.role() == Role.ADMIN) {
                requireAnotherAdmin(person);
            }
            requireManagesNothing(person);
            events.person("PERSON_DEACTIVATED", mongo.save(person.deactivated()), me.id());
        });
    }

    // For identity-service

    public Optional<Person> findForSignIn(String phone) {
        return Optional.ofNullable(mongo.findOne(Query.query(Criteria.where("phoneHash").is(cipher.hash(phone))), Person.class))
                .filter(Person::maySignIn);
    }

    public Optional<Person> activate(String personId) {
        return transactions.run(() -> {
            Person person = mongo.findById(personId, Person.class);
            if (person == null || !person.maySignIn()) {
                return Optional.<Person>empty();
            }
            if (person.status() == Status.ACTIVE) {
                return Optional.of(person);
            }
            Person active = mongo.save(person.activated());
            events.person("PERSON_ACTIVATED", active, active.id());
            return Optional.of(active);
        });
    }

    /** For notification-service, which needs the number to send an invite. */
    public Optional<String> phoneOf(String personId) {
        return Optional.ofNullable(mongo.findById(personId, Person.class)).filter(Person::maySignIn)
                .map(person -> cipher.decrypt(person.phoneEncrypted()));
    }

    /** For calendar-service, which looks these people up in Microsoft 365. */
    public List<WorkEmail> workEmails(String organisationId) {
        return mongo.find(Query.query(Criteria.where("organisationId").is(organisationId).and("workEmailHash").exists(true)), Person.class)
                .stream().filter(Person::maySignIn)
                .map(person -> new WorkEmail(person.id(), cipher.decrypt(person.workEmailEncrypted()))).toList();
    }

    // Rules

    private Person find(String organisationId, String personId) {
        Person person = mongo.findById(personId, Person.class);
        if (person == null || !person.organisationId().equals(organisationId)) {
            throw ApiException.notFound("Person");
        }
        return person;
    }

    private void requireManager(String organisationId, String personId, Role role, String managerId) {
        if (managerId == null) {
            if (role == Role.EMPLOYEE) {
                throw ApiException.invalid("MANAGER_REQUIRED", "Choose who this employee reports to");
            }
            return;
        }
        Person manager = mongo.findById(managerId, Person.class);
        if (manager == null || !manager.organisationId().equals(organisationId) || !manager.maySignIn()
                || !manager.role().canManagePeople() || managerId.equals(personId)) {
            throw ApiException.conflict("NOT_A_MANAGER", "The person they report to must be another manager or admin");
        }
    }

    private void requireFreeWorkEmail(String organisationId, String personId, String workEmail) {
        if (workEmail != null && mongo.exists(Query.query(Criteria.where("organisationId").is(organisationId)
                .and("workEmailHash").is(cipher.hash(workEmail)).and("_id").ne(personId)), Person.class)) {
            throw ApiException.conflict("WORK_EMAIL_IN_USE", "Someone else already has this work e-mail address");
        }
    }

    private static String normalEmail(String email) {
        return email == null || email.isBlank() ? null : email.strip().toLowerCase(Locale.ROOT);
    }

    private void requireProjects(CurrentPerson me, List<String> projectIds) {
        for (String projectId : projectIds) {
            ProjectCopy project = mongo.findById(projectId, ProjectCopy.class);
            if (project == null || !project.organisationId().equals(me.organisationId()) || !project.isActive()) {
                throw ApiException.conflict("UNKNOWN_PROJECT", "One of these projects does not exist or is archived");
            }
            if (!me.isAdmin() && !me.id().equals(project.managerId())) {
                throw ApiException.notAllowed("NOT_YOUR_PROJECT", "You can only add people to projects you manage");
            }
        }
    }

    private static void requireNotDeactivated(Person person) {
        if (person.status() == Status.DEACTIVATED) {
            throw ApiException.conflict("DEACTIVATED", "This person has been deactivated");
        }
    }

    private void requireAnotherAdmin(Person person) {
        if (!mongo.exists(Query.query(Criteria.where("organisationId").is(person.organisationId())
                .and("role").is(Role.ADMIN).and("status").is(Status.ACTIVE).and("_id").ne(person.id())), Person.class)) {
            throw ApiException.conflict("LAST_ADMIN", "Make someone else an active admin first");
        }
    }

    private void requireManagesNothing(Person person) {
        if (mongo.exists(Query.query(Criteria.where("organisationId").is(person.organisationId())
                .and("managerId").is(person.id()).and("status").ne(Status.DEACTIVATED)), Person.class)) {
            throw ApiException.conflict("HAS_TEAM", "Move their team to another manager first");
        }
        if (mongo.exists(Query.query(Criteria.where("organisationId").is(person.organisationId())
                .and("managerId").is(person.id()).and("status").is("ACTIVE")), ProjectCopy.class)) {
            throw ApiException.conflict("HAS_PROJECTS", "Give their projects to another manager first");
        }
    }

    // Views

    private static Created created(Person person) {
        return new Created(person.id(), person.status(), person.version());
    }

    private Details details(Person person) {
        Person manager = person.managerId() == null ? null : mongo.findById(person.managerId(), Person.class);
        return new Details(person.id(), person.name(), cipher.decrypt(person.phoneEncrypted()),
                person.workEmailEncrypted() == null ? null : cipher.decrypt(person.workEmailEncrypted()), person.role(),
                person.status(), person.managerId(), manager == null ? null : manager.name(), person.version());
    }

    private List<Summary> summaries(List<Person> people) {
        List<String> ids = people.stream().map(Person::id).toList();
        Map<String, Integer> projectCounts = new HashMap<>();
        mongo.find(Query.query(Criteria.where("status").is("ACTIVE").orOperator(
                Criteria.where("memberIds").in(ids), Criteria.where("managerId").in(ids))), ProjectCopy.class)
                .forEach(project -> ids.stream()
                        .filter(id -> id.equals(project.managerId()) || project.memberIds().contains(id))
                        .forEach(id -> projectCounts.merge(id, 1, Integer::sum)));
        return people.stream().map(person -> new Summary(person.id(), person.name(), person.role(), person.status(),
                person.managerId(), projectCounts.getOrDefault(person.id(), 0))).toList();
    }
}
