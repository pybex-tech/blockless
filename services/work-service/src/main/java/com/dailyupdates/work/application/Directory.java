package com.dailyupdates.work.application;

import java.time.Clock;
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
import com.dailyupdates.work.domain.OrganisationCopy;
import com.dailyupdates.work.domain.PersonCopy;
import com.dailyupdates.work.domain.Project;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

/** Looks up people and projects, and how they relate. */
@Component
class Directory {

    private static final String DEFAULT_TIME_ZONE = "Asia/Kolkata";

    private final MongoTemplate mongo;
    private final Clock clock;

    Directory(MongoTemplate mongo, Clock clock) {
        this.mongo = mongo;
        this.clock = clock;
    }

    LocalDate today(String organisationId) {
        OrganisationCopy organisation = mongo.findById(organisationId, OrganisationCopy.class);
        return LocalDate.now(clock.withZone(ZoneId.of(organisation == null ? DEFAULT_TIME_ZONE : organisation.timeZone())));
    }

    /** Someone in this organisation who has not been deactivated. */
    PersonCopy person(String organisationId, String personId) {
        PersonCopy person = mongo.findById(personId, PersonCopy.class);
        if (person == null || !person.organisationId().equals(organisationId) || !person.canWork()) {
            throw ApiException.conflict("UNKNOWN_PERSON", "This person does not exist or has been deactivated");
        }
        return person;
    }

    Map<String, PersonCopy> people(Collection<String> ids) {
        return mongo.find(Query.query(Criteria.where("_id").in(ids)), PersonCopy.class).stream()
                .collect(Collectors.toMap(PersonCopy::id, Function.identity()));
    }

    /** The project, or 404 if it is hidden from this person. */
    Project project(CurrentPerson me, String projectId) {
        Project project = mongo.findById(projectId, Project.class);
        if (project == null || !project.organisationId().equals(me.organisationId())
                || !Permissions.canSeeProject(me, link(me, project))) {
            throw ApiException.notFound("Project");
        }
        return project;
    }

    ProjectLink link(CurrentPerson me, Project project) {
        boolean teamMemberOnProject = me.isManager() && mongo.exists(Query.query(
                Criteria.where("managerId").is(me.id()).and("_id").in(project.memberIds())), PersonCopy.class);
        return new ProjectLink(project.hasMember(me.id()), me.id().equals(project.managerId()), teamMemberOnProject);
    }

    /** Matches the projects this person can see. The same rule as {@link Permissions#canSeeProject}, as a query. */
    Criteria visibleProjects(CurrentPerson me) {
        Criteria inOrganisation = Criteria.where("organisationId").is(me.organisationId());
        if (me.isAdmin()) {
            return inOrganisation;
        }
        List<String> memberIds = me.isManager()
                ? java.util.stream.Stream.concat(java.util.stream.Stream.of(me.id()), team(me).stream()).toList()
                : List.of(me.id());
        return inOrganisation.orOperator(
                Criteria.where("members.personId").in(memberIds), Criteria.where("managerId").is(me.id()));
    }

    private List<String> team(CurrentPerson me) {
        return mongo.find(Query.query(Criteria.where("organisationId").is(me.organisationId()).and("managerId").is(me.id())),
                PersonCopy.class).stream().map(PersonCopy::id).toList();
    }
}
