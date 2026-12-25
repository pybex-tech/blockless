package com.dailyupdates.dashboard.application;

import java.time.LocalDate;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import com.dailyupdates.dashboard.domain.DayPost;
import com.dailyupdates.dashboard.domain.TaskCopy;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Component;

import static org.springframework.data.mongodb.core.aggregation.Aggregation.group;
import static org.springframework.data.mongodb.core.aggregation.Aggregation.match;
import static org.springframework.data.mongodb.core.aggregation.Aggregation.newAggregation;
import static org.springframework.data.mongodb.core.aggregation.Aggregation.project;
import static org.springframework.data.mongodb.core.aggregation.Aggregation.replaceRoot;
import static org.springframework.data.mongodb.core.aggregation.Aggregation.sort;

/** The database queries. A null projectId means every project. */
@Component
class DashboardData {

    private static final List<String> OPEN = List.of("PENDING", "ON_TRACK", "BLOCKED");

    /** Someone with open tasks in a project. */
    record Assignment(String assigneeId, String projectId) {
    }

    private record PersonId(String id) {
    }

    private record LastPost(String id, LocalDate date) {
    }

    private final MongoTemplate mongo;

    DashboardData(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    Set<Assignment> openAssignments(String organisationId, Collection<String> personIds, String projectId) {
        Criteria criteria = Criteria.where("organisationId").is(organisationId).and("status").in(OPEN).and("assigneeId").in(personIds);
        return new HashSet<>(mongo.aggregate(newAggregation(match(inProject(criteria, projectId)),
                group("assigneeId", "projectId"), project("assigneeId", "projectId").andExclude("_id")),
                TaskCopy.class, Assignment.class).getMappedResults());
    }

    List<TaskCopy> openTasks(String organisationId, String personId) {
        return mongo.find(Query.query(Criteria.where("organisationId").is(organisationId).and("status").in(OPEN)
                .and("assigneeId").is(personId)), TaskCopy.class);
    }

    List<TaskCopy> blockedTasks(String organisationId, Collection<String> personIds, String projectId) {
        Criteria criteria = Criteria.where("organisationId").is(organisationId).and("status").is("BLOCKED").and("assigneeId").in(personIds);
        return mongo.find(Query.query(inProject(criteria, projectId)), TaskCopy.class);
    }

    Map<String, TaskCopy> tasks(Collection<String> ids) {
        return mongo.find(Query.query(Criteria.where("_id").in(ids)), TaskCopy.class).stream()
                .collect(Collectors.toMap(TaskCopy::id, Function.identity()));
    }

    Set<String> whoPosted(String organisationId, LocalDate day, Collection<String> personIds, String projectId) {
        Criteria criteria = Criteria.where("organisationId").is(organisationId).and("workDate").is(day).and("personId").in(personIds);
        return mongo.aggregate(newAggregation(match(inProject(criteria, projectId)), group("personId")),
                DayPost.class, PersonId.class).getMappedResults().stream().map(PersonId::id).collect(Collectors.toSet());
    }

    /** The last working day each person posted on. People who never posted are missing. */
    Map<String, LocalDate> lastPosts(String organisationId, Collection<String> personIds, String projectId) {
        Criteria criteria = Criteria.where("organisationId").is(organisationId).and("personId").in(personIds);
        return mongo.aggregate(newAggregation(match(inProject(criteria, projectId)), group("personId").max("workDate").as("date")),
                DayPost.class, LastPost.class).getMappedResults().stream().collect(Collectors.toMap(LastPost::id, LastPost::date));
    }

    /** The update that made each of these tasks blocked, by task ID. */
    Map<String, DayPost> latestBlockedPosts(Collection<String> taskIds) {
        return mongo.aggregate(newAggregation(match(Criteria.where("taskId").in(taskIds)),
                        sort(Sort.Direction.ASC, "taskId", "writtenAt"), match(Criteria.where("status").is("BLOCKED")),
                        group("taskId").last(Aggregation.ROOT).as("post"), replaceRoot("post")),
                DayPost.class, DayPost.class).getMappedResults().stream().collect(Collectors.toMap(DayPost::taskId, Function.identity()));
    }

    List<DayPost> posts(String organisationId, String personId, LocalDate day) {
        return mongo.find(Query.query(Criteria.where("organisationId").is(organisationId).and("personId").is(personId)
                .and("workDate").is(day)), DayPost.class);
    }

    private static Criteria inProject(Criteria criteria, String projectId) {
        return projectId == null ? criteria : criteria.and("projectId").is(projectId);
    }
}
