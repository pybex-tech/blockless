package com.dailyupdates.common.security;

import java.util.Objects;

/**
 * Who may do what, from section 3 of ARCHITECTURE.md. Services look up the facts and ask here for the answer.
 */
public final class Permissions {

    /** How a person relates to a project. */
    public record ProjectLink(boolean member, boolean projectManager, boolean teamMemberOnProject) {
    }

    private Permissions() {
    }

    // People

    public static boolean canListPeople(CurrentPerson me) {
        return me.role().canManagePeople();
    }

    public static boolean canSeePerson(CurrentPerson me, String personId, String theirManagerId) {
        return me.isAdmin() || me.id().equals(personId) || isTeamMember(me, theirManagerId);
    }

    /** Managers add employees to their own team. Only admins can create other managers and admins. */
    public static boolean canAddPerson(CurrentPerson me, Role newRole, String newManagerId) {
        return me.isAdmin() || (newRole == Role.EMPLOYEE && isTeamMember(me, newManagerId));
    }

    public static boolean canResendInvite(CurrentPerson me, String theirManagerId) {
        return me.isAdmin() || isTeamMember(me, theirManagerId);
    }

    public static boolean canChangePeople(CurrentPerson me) {
        return me.isAdmin();
    }

    public static boolean canChangeOrganisation(CurrentPerson me) {
        return me.isAdmin();
    }

    /** Company holidays, and the connection to Microsoft 365. */
    public static boolean canChangeCalendar(CurrentPerson me) {
        return me.isAdmin();
    }

    // Projects

    public static boolean canCreateProject(CurrentPerson me, String projectManagerId) {
        return me.isAdmin() || (me.isManager() && me.id().equals(projectManagerId));
    }

    public static boolean canSeeProject(CurrentPerson me, ProjectLink link) {
        return me.isAdmin() || link.member() || link.projectManager() || (me.isManager() && link.teamMemberOnProject());
    }

    public static boolean canEditProject(CurrentPerson me, ProjectLink link) {
        return me.isAdmin() || (me.isManager() && link.projectManager());
    }

    /** Managers add people from their own team, or themselves. Admins can add anyone. */
    public static boolean canAddToProject(CurrentPerson me, String personId, String theirManagerId) {
        return me.isAdmin() || (me.isManager() && (me.id().equals(personId) || isTeamMember(me, theirManagerId)));
    }

    // Tasks

    /** Anyone on a project can create tasks in it, and give any of its tasks to anyone else on it. */
    public static boolean canAssignTasks(CurrentPerson me, ProjectLink link) {
        return canSeeProject(me, link);
    }

    public static boolean canEditTask(CurrentPerson me, ProjectLink link, String creatorId) {
        return canSeeProject(me, link) && (me.isAdmin() || me.isManager() || me.id().equals(creatorId));
    }

    // Updates and comments

    /** Only the person doing the task reports on it. */
    public static boolean canPostUpdate(CurrentPerson me, String assigneeId) {
        return me.id().equals(assigneeId);
    }

    public static boolean canDeleteComment(CurrentPerson me, String authorId) {
        return me.isAdmin() || me.id().equals(authorId);
    }

    public static boolean canSeeTeamFeed(CurrentPerson me) {
        return me.role().canManagePeople();
    }

    public static boolean canRemind(CurrentPerson me, String theirManagerId) {
        return me.isAdmin() || isTeamMember(me, theirManagerId);
    }

    // Location

    public static boolean canSeeTeamLocation(CurrentPerson me) {
        return me.role().canManagePeople();
    }

    /** Teammates never see where someone is. */
    public static boolean canSeeLocation(CurrentPerson me, String personId, String theirManagerId) {
        return canSeePerson(me, personId, theirManagerId);
    }

    private static boolean isTeamMember(CurrentPerson me, String theirManagerId) {
        return me.isManager() && Objects.equals(me.id(), theirManagerId);
    }
}
