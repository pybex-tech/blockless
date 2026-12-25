package com.dailyupdates.common.directory;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.security.Permissions;
import com.dailyupdates.common.security.Permissions.ProjectLink;
import com.dailyupdates.common.web.ApiException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

/** Looks up people and projects in this service's own copies, and how they relate. */
public class Directory {

    private static final ZoneId DEFAULT_ZONE = ZoneId.of("Asia/Kolkata");

    private final MongoTemplate mongo;
    private final Clock clock;

    Directory(MongoTemplate mongo, Clock clock) {
        this.mongo = mongo;
        this.clock = clock;
    }

    public LocalDate today(String organisationId) {
        return dayOf(organisationId, clock.instant());
    }

    /** The date it was in the organisation's time zone. */
    public LocalDate dayOf(String organisationId, Instant time) {
        OrganisationCopy organisation = organisation(organisationId);
        return LocalDate.ofInstant(time, organisation == null ? DEFAULT_ZONE : organisation.zone());
    }

    /** Null if its event hasn't arrived yet. */
    public OrganisationCopy organisation(String organisationId) {
        return mongo.findById(organisationId, OrganisationCopy.class);
    }

    /** Null if unknown or in another organisation. */
    public PersonCopy person(String organisationId, String personId) {
        PersonCopy person = personId == null ? null : mongo.findById(personId, PersonCopy.class);
        return person == null || !person.organisationId().equals(organisationId) ? null : person;
    }

    public Map<String, PersonCopy> people(Collection<String> ids) {
        return byId(ids, PersonCopy.class, PersonCopy::id);
    }

    public Map<String, ProjectCopy> projects(Collection<String> ids) {
        return byId(ids, ProjectCopy.class, ProjectCopy::id);
    }

    /** The IDs of everyone who reports to this person. */
    public List<String> team(CurrentPerson me) {
        return mongo.find(Query.query(Criteria.where("organisationId").is(me.organisationId()).and("managerId").is(me.id())),
                PersonCopy.class).stream().map(PersonCopy::id).toList();
    }

    /**
     * A manager's own reports, or everyone else for an admin. Leaves out people who were deactivated.
     *
     * @param projectId limits it to people on this project, 404 if that is hidden. May be null
     */
    public List<PersonCopy> team(CurrentPerson me, String projectId) {
        Collection<String> members = projectId == null ? null : project(me, projectId).memberIds();
        Criteria criteria = Criteria.where("organisationId").is(me.organisationId());
        if (!me.isAdmin()) {
            criteria.and("managerId").is(me.id());
        }
        if (members != null) {
            criteria.and("_id").in(members);
        }
        return mongo.find(Query.query(criteria), PersonCopy.class).stream()
                .filter(person -> !person.isDeactivated() && !person.id().equals(me.id())).toList();
    }

    /** The project, or 404 if it is hidden from this person. */
    public ProjectCopy project(CurrentPerson me, String projectId) {
        ProjectCopy project = mongo.findById(projectId, ProjectCopy.class);
        if (project == null || !canSee(me, project)) {
            throw ApiException.notFound("Project");
        }
        return project;
    }

    public boolean canSee(PersonCopy person, ProjectCopy project) {
        return !person.isDeactivated() && canSee(person.asCurrentPerson(), project);
    }

    private boolean canSee(CurrentPerson person, ProjectCopy project) {
        return project.organisationId().equals(person.organisationId()) && Permissions.canSeeProject(person, link(person, project));
    }

    private ProjectLink link(CurrentPerson person, ProjectCopy project) {
        boolean teamMemberOnProject = person.isManager() && mongo.exists(Query.query(
                Criteria.where("managerId").is(person.id()).and("_id").in(project.memberIds())), PersonCopy.class);
        return new ProjectLink(project.memberIds().contains(person.id()), person.id().equals(project.managerId()), teamMemberOnProject);
    }

    private <T> Map<String, T> byId(Collection<String> ids, Class<T> type, Function<T, String> id) {
        return mongo.find(Query.query(Criteria.where("_id").in(ids)), type).stream()
                .collect(Collectors.toMap(id, Function.identity()));
    }
}
