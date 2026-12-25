package com.dailyupdates.common.security;

import com.dailyupdates.common.security.Permissions.ProjectLink;
import org.junit.jupiter.api.Test;

import static com.dailyupdates.common.security.Role.ADMIN;
import static com.dailyupdates.common.security.Role.EMPLOYEE;
import static com.dailyupdates.common.security.Role.MANAGER;
import static org.assertj.core.api.Assertions.assertThat;

class PermissionsTest {

    private static final ProjectLink NONE = new ProjectLink(false, false, false);
    private static final ProjectLink MEMBER = new ProjectLink(true, false, false);
    private static final ProjectLink RUNS_IT = new ProjectLink(false, true, false);
    private static final ProjectLink TEAM_ON_IT = new ProjectLink(false, false, true);

    private final CurrentPerson employee = new CurrentPerson("rohan", "org", EMPLOYEE, "s");
    private final CurrentPerson manager = new CurrentPerson("meera", "org", MANAGER, "s");
    private final CurrentPerson admin = new CurrentPerson("sameer", "org", ADMIN, "s");

    @Test
    void managersAddOnlyEmployeesToTheirOwnTeam() {
        assertThat(Permissions.canAddPerson(manager, EMPLOYEE, "meera")).isTrue();
        assertThat(Permissions.canAddPerson(manager, EMPLOYEE, "other")).isFalse();
        assertThat(Permissions.canAddPerson(manager, MANAGER, "meera")).isFalse();
        assertThat(Permissions.canAddPerson(manager, ADMIN, "meera")).isFalse();
        assertThat(Permissions.canAddPerson(employee, EMPLOYEE, "rohan")).isFalse();
        assertThat(Permissions.canAddPerson(admin, ADMIN, null)).isTrue();
    }

    @Test
    void managersCreateOnlyProjectsTheyManage() {
        assertThat(Permissions.canCreateProject(manager, "meera")).isTrue();
        assertThat(Permissions.canCreateProject(manager, "other")).isFalse();
        assertThat(Permissions.canCreateProject(employee, "rohan")).isFalse();
        assertThat(Permissions.canCreateProject(admin, "meera")).isTrue();
    }

    @Test
    void anyoneOnAProjectCanAssignItsTasks() {
        assertThat(Permissions.canAssignTasks(employee, MEMBER)).isTrue();
        assertThat(Permissions.canAssignTasks(employee, NONE)).isFalse();
        assertThat(Permissions.canAssignTasks(manager, RUNS_IT)).isTrue();
        assertThat(Permissions.canAssignTasks(manager, TEAM_ON_IT)).isTrue();
        assertThat(Permissions.canAssignTasks(admin, NONE)).isTrue();
    }

    @Test
    void employeesEditOnlyTasksTheyCreated() {
        assertThat(Permissions.canEditTask(employee, MEMBER, "rohan")).isTrue();
        assertThat(Permissions.canEditTask(employee, MEMBER, "neha")).isFalse();
        assertThat(Permissions.canEditTask(employee, NONE, "rohan")).isFalse();
        assertThat(Permissions.canEditTask(manager, TEAM_ON_IT, "neha")).isTrue();
    }

    @Test
    void onlyTheProjectsManagerOrAnAdminEditsAProject() {
        assertThat(Permissions.canEditProject(manager, RUNS_IT)).isTrue();
        assertThat(Permissions.canEditProject(manager, TEAM_ON_IT)).isFalse();
        assertThat(Permissions.canEditProject(employee, MEMBER)).isFalse();
        assertThat(Permissions.canEditProject(admin, NONE)).isTrue();
    }

    @Test
    void peopleSeeThemselvesTheirTeamOrEveryone() {
        assertThat(Permissions.canSeePerson(employee, "rohan", "meera")).isTrue();
        assertThat(Permissions.canSeePerson(employee, "neha", "meera")).isFalse();
        assertThat(Permissions.canSeePerson(manager, "rohan", "meera")).isTrue();
        assertThat(Permissions.canSeePerson(manager, "vikram", "other")).isFalse();
        assertThat(Permissions.canSeePerson(admin, "vikram", "other")).isTrue();
    }
}
