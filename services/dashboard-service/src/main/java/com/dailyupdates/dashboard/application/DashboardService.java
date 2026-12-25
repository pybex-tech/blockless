package com.dailyupdates.dashboard.application;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import com.dailyupdates.common.directory.Directory;
import com.dailyupdates.common.directory.OrganisationCopy;
import com.dailyupdates.common.directory.PersonCopy;
import com.dailyupdates.common.directory.ProjectCopy;
import com.dailyupdates.common.directory.WorkCalendar;
import com.dailyupdates.common.security.CurrentPerson;
import com.dailyupdates.common.security.Permissions;
import com.dailyupdates.common.web.ApiException;
import com.dailyupdates.dashboard.application.DashboardData.Assignment;
import com.dailyupdates.dashboard.domain.DayPost;
import com.dailyupdates.dashboard.domain.TaskCopy;
import org.springframework.stereotype.Service;

@Service
public class DashboardService {

    /** The lists stop here, the counts don't. A reminder can go to this many people at once. */
    static final int LONGEST_LIST = 200;
    private static final Comparator<PersonCopy> BY_NAME =
            Comparator.comparing(PersonCopy::name, String.CASE_INSENSITIVE_ORDER).thenComparing(PersonCopy::id);

    public record Named(String id, String name) {
    }

    /**
     * Everyone in the team is in exactly one of the four "people" counts.
     *
     * @param peopleNotPosted    have open tasks, but no update today
     * @param peopleWithoutTasks have nothing to post about
     * @param peopleOff          don't work today, and haven't posted. Weekends, holidays and leave
     * @param onLeave            the ones among them who are on leave
     * @param blockedTasks       tasks blocked now, also if they were reported on an earlier day
     */
    public record TeamToday(LocalDate date, int teamSize, int peoplePosted, int peopleNotPosted, int peopleWithoutTasks,
                            int peopleOff, int blockedTasks, List<Named> onLeave, List<Blocked> blocked, List<NotPosted> notPosted) {
    }

    /** @param person   who has the task now
     *  @param postedBy who said it is blocked, which may be someone who had it before */
    public record Blocked(Named task, Named project, Named person, Named postedBy, String note, Instant writtenAt, Instant postedAt) {
    }

    /** @param lastUpdateDate null if they never posted */
    public record NotPosted(String id, String name, LocalDate lastUpdateDate) {
    }

    /** @param total null for earlier days, because which tasks were open then isn't known */
    public record PersonDay(Named person, LocalDate date, Integer total, int updated, List<DayTask> tasks) {
    }

    /** @param update null if there is none for this day */
    public record DayTask(Named task, Named project, String status, LocalDate dueDate, Post update) {
    }

    public record Post(String id, String note, Instant writtenAt, Instant postedAt) {
    }

    private final Directory directory;
    private final WorkCalendar calendar;
    private final DashboardData data;

    DashboardService(Directory directory, WorkCalendar calendar, DashboardData data) {
        this.directory = directory;
        this.calendar = calendar;
        this.data = data;
    }

    public TeamToday teamToday(CurrentPerson me, String projectId) {
        if (!Permissions.canSeeTeamFeed(me)) {
            throw ApiException.notAllowed("NOT_ALLOWED", "Only managers and admins can see the team's day");
        }
        String organisationId = me.organisationId();
        LocalDate today = directory.today(organisationId);
        List<PersonCopy> team = directory.team(me, projectId);
        Map<String, PersonCopy> people = team.stream().collect(Collectors.toMap(PersonCopy::id, Function.identity()));

        Set<String> posted = data.whoPosted(organisationId, today, people.keySet(), projectId);
        Set<String> withTasks = peopleWithTasks(data.openAssignments(organisationId, people.keySet(), projectId));
        OrganisationCopy organisation = directory.organisation(organisationId);
        Set<String> working = organisation == null ? people.keySet() : calendar.working(organisation, people.keySet(), today);
        List<PersonCopy> notPosted = new ArrayList<>();
        List<PersonCopy> off = new ArrayList<>();
        int withoutTasks = 0;
        for (PersonCopy person : team) {
            if (posted.contains(person.id())) {
                continue;
            }
            if (!working.contains(person.id())) {
                off.add(person);
            } else if (!withTasks.contains(person.id())) {
                withoutTasks++;
            } else {
                notPosted.add(person);
            }
        }
        List<Blocked> blocked = blocked(organisationId, people, projectId);
        return new TeamToday(today, team.size(), posted.size(), notPosted.size(), withoutTasks, off.size(),
                blocked.size(), onLeave(off, today), blocked.stream().limit(LONGEST_LIST).toList(), notPosted(organisationId, notPosted, projectId));
    }

    /** @param date null means today */
    public PersonDay personDay(CurrentPerson me, String personId, LocalDate date) {
        PersonCopy person = directory.person(me.organisationId(), personId);
        if (person == null || !Permissions.canSeePerson(me, person.id(), person.managerId())) {
            throw ApiException.notFound("Person");
        }
        LocalDate today = directory.today(me.organisationId());
        LocalDate day = date == null ? today : date;
        if (day.isAfter(today)) {
            throw ApiException.invalid("DATE_IN_FUTURE", "Choose today or an earlier day");
        }
        List<DayPost> posts = data.posts(me.organisationId(), personId, day);
        Set<String> updated = posts.stream().map(DayPost::taskId).collect(Collectors.toSet());
        List<TaskCopy> waiting = !day.equals(today) ? List.of() : data.openTasks(me.organisationId(), personId).stream()
                .filter(task -> !updated.contains(task.id())).toList();
        Map<String, TaskCopy> tasks = data.tasks(updated);
        Map<String, ProjectCopy> projects = directory.projects(Stream.concat(posts.stream().map(DayPost::projectId),
                waiting.stream().map(TaskCopy::projectId)).distinct().toList());

        Stream<DayTask> done = posts.stream().sorted(Comparator.comparing(DayPost::writtenAt).reversed()).map(post -> {
            TaskCopy task = tasks.get(post.taskId());
            return new DayTask(new Named(post.taskId(), task == null ? null : task.name()), named(projects, post.projectId()),
                    post.status(), task == null ? null : task.dueDate(),
                    new Post(post.updateId(), post.note(), post.writtenAt(), post.postedAt()));
        });
        Stream<DayTask> toDo = waiting.stream().filter(task -> isActive(projects.get(task.projectId())))
                .sorted(Comparator.comparing(TaskCopy::dueDate, Comparator.nullsLast(Comparator.naturalOrder())).thenComparing(TaskCopy::id))
                .map(task -> new DayTask(new Named(task.id(), task.name()), named(projects, task.projectId()),
                        task.status(), task.dueDate(), null));
        List<DayTask> all = Stream.concat(done, toDo).toList();
        return new PersonDay(new Named(person.id(), person.name()), day, day.equals(today) ? all.size() : null, posts.size(), all);
    }

    private Set<String> peopleWithTasks(Collection<Assignment> assignments) {
        Map<String, ProjectCopy> projects = directory.projects(assignments.stream().map(Assignment::projectId).distinct().toList());
        return assignments.stream().filter(assignment -> isActive(projects.get(assignment.projectId())))
                .map(Assignment::assigneeId).collect(Collectors.toSet());
    }

    /** The newest first. */
    private List<Blocked> blocked(String organisationId, Map<String, PersonCopy> team, String projectId) {
        List<TaskCopy> tasks = data.blockedTasks(organisationId, team.keySet(), projectId);
        Map<String, ProjectCopy> projects = directory.projects(tasks.stream().map(TaskCopy::projectId).distinct().toList());
        Map<String, DayPost> posts = data.latestBlockedPosts(tasks.stream().map(TaskCopy::id).toList());
        Map<String, PersonCopy> authors = directory.people(posts.values().stream().map(DayPost::personId).distinct().toList());
        return tasks.stream().filter(task -> isActive(projects.get(task.projectId()))).map(task -> {
            DayPost post = posts.get(task.id()); // may still be on its way
            PersonCopy author = post == null ? null : authors.get(post.personId());
            return new Blocked(new Named(task.id(), task.name()), named(projects, task.projectId()),
                    new Named(task.assigneeId(), team.get(task.assigneeId()).name()),
                    author == null ? null : new Named(author.id(), author.name()),
                    post == null ? null : post.note(), post == null ? null : post.writtenAt(), post == null ? null : post.postedAt());
        }).sorted(Comparator.comparing(Blocked::writtenAt, Comparator.nullsFirst(Comparator.reverseOrder()))).toList();
    }

    private List<Named> onLeave(List<PersonCopy> off, LocalDate today) {
        Set<String> onLeave = calendar.onLeave(off.stream().map(PersonCopy::id).toList(), today);
        return off.stream().filter(person -> onLeave.contains(person.id())).sorted(BY_NAME).limit(LONGEST_LIST)
                .map(person -> new Named(person.id(), person.name())).toList();
    }

    private List<NotPosted> notPosted(String organisationId, List<PersonCopy> people, String projectId) {
        List<PersonCopy> shown = people.stream().sorted(BY_NAME).limit(LONGEST_LIST).toList();
        Map<String, LocalDate> last = data.lastPosts(organisationId, shown.stream().map(PersonCopy::id).toList(), projectId);
        return shown.stream().map(person -> new NotPosted(person.id(), person.name(), last.get(person.id()))).toList();
    }

    private static boolean isActive(ProjectCopy project) {
        return project != null && !project.isArchived();
    }

    private static Named named(Map<String, ProjectCopy> projects, String id) {
        return new Named(id, projects.containsKey(id) ? projects.get(id).name() : null);
    }
}
