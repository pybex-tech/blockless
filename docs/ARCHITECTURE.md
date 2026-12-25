# Daily Updates: backend architecture

Backend design for the Daily Updates mobile app: Java, Spring Boot microservices, MongoDB and Kafka. It covers every screen in the mockup.

**Contents**

1. [Overview](#1-overview)
2. [Technology and third-party services](#2-technology-and-third-party-services)
3. [Roles and permissions](#3-roles-and-permissions)
4. [API conventions](#4-api-conventions)
5. [Services and APIs](#5-services-and-apis)
6. [MongoDB design](#6-mongodb-design)
7. [Kafka events](#7-kafka-events)
8. [Key flows](#8-key-flows)
9. [Screen to API map](#9-screen-to-api-map)
10. [Security and privacy](#10-security-and-privacy)
11. [Running it](#11-running-it)
12. [Build phases](#12-build-phases)
13. [Microsoft 365 and Teams](#13-microsoft-365-and-teams)
14. [Decisions](#14-decisions)

---

## 1. Overview

There are nine services behind one API gateway. Each service owns its own database, and no service reads another's collections.

```mermaid
flowchart TB
    app["Mobile app"] --> gw["api-gateway"]

    gw --> identity["identity-service"]
    gw --> people["people-service"]
    gw --> work["work-service"]
    gw --> updates["updates-service"]
    gw --> location["location-service"]
    gw --> media["media-service"]
    gw --> notif["notification-service"]
    gw --> dash["dashboard-service"]
    gw --> cal["calendar-service"]

    people --> kafka{{"Kafka"}}
    work --> kafka
    updates --> kafka
    identity --> kafka
    kafka --> identity
    kafka --> people
    kafka --> work
    kafka --> updates
    kafka --> location
    kafka --> media
    kafka --> notif
    kafka --> dash
    kafka <--> cal
    notif --> cal

    identity --> sms["SMS provider"]
    notif --> sms
    notif --> fcm["Firebase Cloud Messaging"]
    media --> s3["Amazon S3"]
    location --> maps["Google Maps Platform"]
    cal --> ms["Microsoft 365"]
```

| Service | Owns | Data store |
|---|---|---|
| `api-gateway` | Routing, token check, rate limits | Redis |
| `identity-service` | One-time codes, tokens, signed-in devices | MongoDB, Redis |
| `people-service` | People, roles, reporting lines, work hours | MongoDB |
| `work-service` | Projects, project members, tasks | MongoDB |
| `updates-service` | Daily updates, comments | MongoDB |
| `location-service` | Location consent, sharing state, positions | MongoDB, Redis |
| `media-service` | Photos and files | MongoDB, S3 |
| `notification-service` | Alerts inbox, push, invites, reminders | MongoDB |
| `dashboard-service` | Read-only team summaries | MongoDB |
| `calendar-service` | Company holidays, leave, the connection to Microsoft 365 | MongoDB |

### Main design choices

- **Projects and tasks share one service.** Almost every task request needs the project and its members. Splitting them would add a network call to each one.
- **A daily update is what changes a task's status.** `updates-service` stores the update, and `work-service` applies the new status when the Kafka event arrives.
- **Services keep small local copies of what they need.** For example, `updates-service` keeps names and project members from Kafka, so it can check permissions without calling other services.
- **Location coordinates never go through Kafka.** Keeping them in one service makes them simple to restrict and delete.
- **One-time codes never go through Kafka either.** They would sit in the topic's log, and any consumer delay would hold up sign-in.

> **Scale check:** one small team could run this as a single Spring Boot app with the same nine modules, then split it later. Separate services pay off when several teams work on it or parts need to scale independently. The boundaries and APIs below work either way.

---

## 2. Technology and third-party services

### Core stack

Versions checked on 24 December 2026.

| Area | Choice | Notes |
|---|---|---|
| Language | Java 25 (LTS) | Turn on virtual threads |
| Framework | Spring Boot 4.2.x | 4.2.1 is current |
| Gateway, HTTP clients | Spring Cloud 2026.0.x | The release line built on Boot 4.2 |
| Messaging | Apache Kafka 4.x | Uses KRaft, no ZooKeeper. Use the newest version your host offers. On Amazon MSK that is 3.9, the version AWS recommends |
| Event publishing | Debezium 3.x on Kafka Connect | Implements the outbox pattern, see [section 7](#7-kafka-events) |
| Database | MongoDB 8.0 | One database and login per service, on a shared replica set to start. Newer versions exist, but Debezium 3.8 is tested only up to 8.0 |
| Data access | Spring Data MongoDB | Comes with Spring Boot |
| Cache | Redis | Codes, rate limits, live positions. On AWS this is Valkey, its open-source continuation, because AWS stopped at Redis 7 |
| Data changes | Flamingock, when first needed | Each service creates its own collections and indexes at startup. Add Flamingock when you first have to change existing documents. It replaces Mongock, which is deprecated |
| Failure handling | Resilience4j | Timeouts, retries and circuit breakers on outside calls |
| API docs | springdoc-openapi | One OpenAPI file per service. Swagger shows them all, only on a developer's machine |
| Tests | JUnit, Testcontainers | Real MongoDB, Kafka and Redis in tests |

### Third-party services

| Need | Service | Used by |
|---|---|---|
| Sign-in codes and invites | MSG91 (SMS) | identity, notification |
| Push notifications | Firebase Cloud Messaging, which also delivers to iPhones through APNs | notification |
| Map and area names | Google Maps Platform | mobile app, location |
| File storage | Amazon S3 | media |
| Virus scanning | ClamAV, run in the cluster | media |
| Database hosting | MongoDB Atlas, on AWS Mumbai | all except the gateway |
| Other hosting | AWS Mumbai: EKS, MSK, ElastiCache | all |
| Secrets | AWS Secrets Manager | all |
| Metrics and alerts | Prometheus and Grafana, with alerts by email through Amazon SNS | all |
| Logs | Amazon CloudWatch, because EKS sends them there without anything to run | all |
| Traces (later) | The services already support OpenTelemetry. Add Tempo when a slow request is hard to explain | all |
| Crash reports | Firebase Crashlytics | mobile app |
| Build and deploy | GitHub Actions, Argo CD | all |
| Leave and Teams alerts | Microsoft Graph, see [section 13](#13-microsoft-365-and-teams) | calendar |

- **SMS lead time:** business SMS in India needs the sender and message templates registered on a telecom operator's DLT platform. Start early, because sign-in depends on it.
- **SMS provider:** sits behind a Java interface (`SmsSender`), so it can be swapped. MSG91's invite template needs the variables `name` and `organisation`, each cut to 30 characters because of a DLT limit.
- **Google Maps limits** (terms checked on 24 December 2026): an area name may be kept only for the person it was looked up for, so names are never shared between people. Results may only be shown on a Google map or without a map, with Google's attribution. Have someone confirm this reading of [section 6 of the terms](https://cloud.google.com/maps-platform/terms/maps-service-terms).

### Left out on purpose

| Not included | Why | Add it when |
|---|---|---|
| Eureka, Spring Cloud Config | Kubernetes already provides discovery and configuration | You leave Kubernetes |
| Keycloak | Sign-in is only a phone code, which Keycloak doesn't support out of the box | You need company SSO |
| Elasticsearch | MongoDB indexes can search project and people names. Atlas Search is the next step up | You need full-text search across updates |
| Schema registry | Event schemas live in the shared repo and are checked in CI | A second team publishes events |
| Service mesh | Too much to operate for ten services | You need automatic mTLS or traffic splitting |
| WebSockets | Push plus a 30-second map refresh covers these screens | Comments need to feel like live chat |

---

## 3. Roles and permissions

The rules live in one shared library (`common-security`), so changing them is a small edit.

| Action | Employee | Manager | Admin |
|---|---|---|---|
| Post updates on own tasks | Yes | Yes | Yes |
| Comment | Own projects | Own and team's projects | All |
| See projects | Own | Own and team's | All |
| **Create projects** | No | **Yes** | Yes |
| Edit projects, change members | No | Projects they manage | All |
| **Create tasks and assign them to others** | **Own projects** | Own and team's projects | All |
| **Reassign a task** | **Own projects** | Own and team's projects | All |
| Edit or cancel a task | Tasks they created | Own and team's projects | All |
| **Add people** | No | **Employees, to their own team** | Any role |
| Change roles or managers, deactivate people | No | No | Yes |
| See team dashboard and updates feed | No | Own team | All |
| See location | Own only | Own team | All |
| Send reminders | No | Own team | All |
| Change work hours and holidays, connect Microsoft 365 | No | No | Yes |

- **Own projects:** projects the person is a member of or manages.
- **Own team:** people whose `managerId` is that manager.
- **Assigning work:** any member of a project can give a task to any other member, including themselves. The person assigned must be on the same project.
- **Managers adding people:** the new person is always an `EMPLOYEE` reporting to that manager. This stops a manager from creating other managers or admins.
- **Managers creating projects:** they become the project's manager, and can add people from their own team. An admin can add anyone.

The gateway only checks that the token is valid. **Each service checks permissions itself**, because only it knows who belongs to what.

---

## 4. API conventions

| Topic | Rule |
|---|---|
| Base URL | `https://api.example.com/v1` |
| Sign-in | `Authorization: Bearer <access token>` on everything except `/v1/auth/otp`, `/v1/auth/token`, `/v1/auth/refresh` and the page Microsoft sends the browser back to |
| IDs | UUIDv7 |
| Times | UTC in ISO 8601, such as `2026-12-23T04:45:00Z` |
| "Today" | Worked out on the server from the organisation's time zone (`Asia/Kolkata`) |
| Lists | `?limit=20&cursor=...`, returning `items` and `nextCursor` |
| Repeated requests | Creating `POST` calls need an `Idempotency-Key` header, so a retry after lost signal doesn't post twice. File uploads, reminders and location calls don't, because repeating them does no harm |
| Conflicting edits | `PATCH`, and changing a task's assignee, need `If-Match: <version>`; a stale version returns `412` |
| Errors | `application/problem+json` (RFC 9457) |
| Organisation | Taken from the token, never from the request |

Example error:

```json
{
  "type": "https://api.example.com/problems/not-project-member",
  "title": "You are not on this project",
  "status": 403,
  "code": "NOT_PROJECT_MEMBER",
  "traceId": "4bf92f3577b34da6a3ce929d0e0e4736"
}
```

| Code | Meaning |
|---|---|
| `400` | Invalid input |
| `401` | Missing or expired token |
| `403` | Not allowed |
| `404` | Not found, or hidden from this user |
| `409` | Conflicts with the current state |
| `412` | Someone else changed it first |
| `429` | Too many requests |
| `503` | A service is down; try again shortly |

---

## 5. Services and APIs

Paths marked **internal** are for service-to-service calls. The gateway doesn't expose them.

### 5.1 api-gateway

Spring Cloud Gateway. It holds no business logic.

| Path | Goes to |
|---|---|
| `/v1/auth/**` | identity-service |
| `/v1/people/**`, `/v1/organisation/**` | people-service |
| `/v1/projects/**`, `/v1/tasks/**` | work-service |
| `/v1/updates/**`, `/v1/threads/**` | updates-service |
| `/v1/location/**` | location-service |
| `/v1/files/**` | media-service |
| `/v1/notifications/**` | notification-service |
| `/v1/dashboard/**` | dashboard-service |
| `/v1/holidays/**`, `/v1/integrations/**` | calendar-service |

It also:

- validates tokens using the public keys from `identity-service`
- applies rate limits per person, and per IP address on paths that need no token
- rejects sessions that were just revoked, using a short list in Redis
- removes any identity headers sent by the client

### 5.2 identity-service

Signs people in with a phone code and issues tokens.

| Method | Path | Purpose | Who |
|---|---|---|---|
| POST | `/v1/auth/otp` | Send a sign-in code | Public |
| POST | `/v1/auth/token` | Exchange the code for tokens | Public |
| POST | `/v1/auth/refresh` | Get new tokens | Refresh token |
| POST | `/v1/auth/logout` | Sign out this device | Signed in |
| GET | `/v1/auth/sessions` | List signed-in devices | Self |
| DELETE | `/v1/auth/sessions/{sessionId}` | Sign out another device | Self |
| GET | `/internal/.well-known/jwks.json` | Public keys for token checks | Internal |
| POST | `/internal/service-tokens` | Exchange a service's name and secret for a 5-minute token | Internal: updates, notification, calendar |

```http
POST /v1/auth/otp
{ "phone": "+915550104821" }

202 Accepted
{ "challengeId": "0198f3a2-...", "expiresInSeconds": 300, "resendAfterSeconds": 30 }
```

```http
POST /v1/auth/token
{ "challengeId": "0198f3a2-...", "code": "482913", "deviceName": "Pixel 9" }

200 OK
{
  "accessToken": "eyJ...",
  "accessTokenExpiresInSeconds": 600,
  "refreshToken": "r1.9f...",
  "person": { "id": "0198e1...", "name": "Rohan Deshmukh", "role": "EMPLOYEE" }
}
```

- **Codes:** hashed in Redis, valid for 5 minutes, with at most 5 attempts.
- **Unknown numbers:** get the same `202` reply, so nobody can test which numbers are registered.
- **Refresh tokens:** replaced on every use. Reusing an old one ends that session.
- **After sign-in:** the app uses `role` to open My tasks or Team today.
- **Signing out:** publishes `SESSION_ENDED`, so push stops on that phone.
- **Collections:** `sessions`, `refreshTokens`, `signingKeys`

### 5.3 people-service

The source of truth for people, roles, who reports to whom, and work hours.

| Method | Path | Purpose | Who |
|---|---|---|---|
| GET | `/v1/people/me` | My profile | Self |
| GET | `/v1/people?q=&role=&managerId=` | List and search people | Manager (team), admin |
| POST | `/v1/people` | Add a person and send an invite | Manager (employees, own team), admin |
| GET | `/v1/people/{personId}` | One person, including phone number | Self, manager (team), admin |
| PATCH | `/v1/people/{personId}` | Change name, role, manager or work email | Admin |
| POST | `/v1/people/{personId}/invite` | Send the invite again | Manager (team), admin |
| POST | `/v1/people/{personId}/deactivate` | Remove access, keep history | Admin |
| GET | `/v1/organisation` | Work hours, time zone, reminder time | Signed in |
| PATCH | `/v1/organisation` | Change those settings | Admin |
| POST | `/internal/people/lookup` | Find an active or invited person by phone | Internal: identity |
| POST | `/internal/people/{personId}/activate` | Mark an invited person active after first sign-in | Internal: identity |
| GET | `/internal/people/{personId}/contact` | Phone number for an SMS invite | Internal: notification |
| GET | `/internal/people/work-emails?organisationId=` | Work emails, to find people in Microsoft 365 | Internal: calendar |

```http
POST /v1/people
Idempotency-Key: 6e0c...
{
  "name": "Kavya Nair",
  "phone": "+915550107736",
  "role": "EMPLOYEE",
  "managerId": "0198e0...",
  "projectIds": ["0198d1...", "0198d2..."]
}

201 Created
{ "id": "0198f4...", "status": "INVITED", "version": 1 }
```

- **When a manager adds someone:** `role` must be `EMPLOYEE`, `managerId` must be the manager, and `projectIds` must be projects they manage. Anything else returns `403`.
- **Starting projects:** `projectIds` is passed on in the `PERSON_INVITED` event. `work-service` adds the memberships once, when it first sees the person.
- **Status:** `INVITED`, then `ACTIVE` after first sign-in, then `DEACTIVATED`. `identity-service` calls the internal `activate` endpoint at that point.
- **Phone numbers and work emails:** never published to Kafka.
- **Work email:** optional, and unique within the organisation. Send `"workEmail": ""` to remove it.
- **Work hours:** one working week per organisation, Monday to Friday 9:30 am to 6:30 pm by default. Holidays and leave are in [calendar-service](#510-calendar-service).
- **Collections:** `organisations`, `people`, `projectCopies`

### 5.4 work-service

Projects, their members and tasks.

**Projects**

| Method | Path | Purpose | Who |
|---|---|---|---|
| GET | `/v1/projects?q=` | List projects with counts | Signed in |
| POST | `/v1/projects` | Create a project | Manager, admin |
| GET | `/v1/projects/{projectId}` | Project details | Member, manager, admin |
| PATCH | `/v1/projects/{projectId}` | Edit or archive | Project manager, admin |
| GET | `/v1/projects/{projectId}/members` | People on the project | Member, manager, admin |
| PUT | `/v1/projects/{projectId}/members/{personId}` | Add a person | Project manager (own team), admin |
| DELETE | `/v1/projects/{projectId}/members/{personId}` | Remove a person | Project manager, admin |

```http
POST /v1/projects
Idempotency-Key: 4d18...
{
  "name": "Annual stock audit",
  "description": "Count and verify stock at all locations before March.",
  "managerId": "0198e0...",
  "memberIds": ["0198e1...", "0198e2..."]
}

201 Created
{ "id": "0198f7...", "version": 1 }
```

When a manager creates the project, `managerId` must be their own ID. An admin can choose any manager.

**Tasks**

| Method | Path | Purpose | Who |
|---|---|---|---|
| GET | `/v1/tasks?assigneeId=me&projectId=&status=&dueBefore=` | List tasks | Signed in |
| POST | `/v1/tasks` | Create and assign a task | Member, manager, admin |
| GET | `/v1/tasks/{taskId}` | Task details | Member, manager, admin |
| PATCH | `/v1/tasks/{taskId}` | Edit name, details or due date | Creator, manager, admin |
| PUT | `/v1/tasks/{taskId}/assignee` | Give the task to someone else | Member, manager, admin |
| DELETE | `/v1/tasks/{taskId}` | Cancel a task | Creator, manager, admin |

```http
GET /v1/tasks?assigneeId=me

200 OK
{
  "items": [
    {
      "id": "0198f1...",
      "name": "Test barcode scanners at dock 3",
      "project": { "id": "0198d1...", "name": "Warehouse move" },
      "status": "ON_TRACK",
      "dueDate": "2026-12-23",
      "commentCount": 3,
      "updatedToday": true,
      "version": 7
    }
  ],
  "summary": { "total": 4, "needUpdateToday": 2 },
  "nextCursor": null
}
```

```http
POST /v1/tasks
Idempotency-Key: 91bd...
{
  "projectId": "0198d1...",
  "name": "Return faulty scanners to vendor",
  "details": "Two scanners from dock 3. Attach the return slip once it is done.",
  "assigneeId": "0198e3...",
  "dueDate": "2026-12-24"
}
```

```http
PUT /v1/tasks/0198f1.../assignee
If-Match: 7
{ "assigneeId": "0198e2..." }

200 OK
{ "id": "0198f1...", "assigneeId": "0198e2...", "version": 8 }
```

- **Task status:** `PENDING` (new tasks), `ON_TRACK`, `BLOCKED`, `COMPLETED`. `PATCH` can't change it; only a posted update can.
- **Assigning and reassigning:** open to any member of the project. The new assignee must also be a member, or the call returns `409`. Finished and cancelled tasks can't be reassigned.
- **After a reassignment:** only the new assignee can post updates. Earlier updates stay under the name of whoever wrote them.
- **Default task list:** leaves out cancelled tasks and ones finished before today. Use `status=COMPLETED` to see older ones.
- **Removing a member:** refused with `409` while they still have open tasks in the project.
- **Collections:** `projects` (members inside each project), `tasks`, `projectDays` (updates per project per day), `personCopies`, `organisationCopies`

### 5.5 updates-service

Daily updates and the comments under each task.

| Method | Path | Purpose | Who |
|---|---|---|---|
| POST | `/v1/updates` | Post an update | Task assignee |
| GET | `/v1/updates?personId=me&from=&to=` | My updates by date | Self |
| GET | `/v1/updates?date=&projectId=&status=&personId=` | Team feed | Manager (team), admin |
| GET | `/v1/updates/{updateId}` | One update | Member, manager, admin |
| GET | `/v1/threads/{taskId}` | Updates and comments on a task, oldest first | Member, manager, admin |
| POST | `/v1/threads/{taskId}/comments` | Add a comment | Member, manager, admin |
| DELETE | `/v1/threads/{taskId}/comments/{commentId}` | Delete own comment | Author, admin |

```http
POST /v1/updates
Idempotency-Key: c2a7...
{
  "taskId": "0198f1...",
  "status": "BLOCKED",
  "note": "Out of label rolls for racks E and F.",
  "fileIds": ["0198f5..."],
  "writtenAt": "2026-12-23T04:45:00Z"
}

201 Created
{
  "id": "0198f6...",
  "taskId": "0198f1...",
  "status": "BLOCKED",
  "workDate": "2026-12-23",
  "postedAt": "2026-12-23T04:45:03Z"
}
```

- **Required choice:** `status` has no default, so nobody reports "Blocked" by accident. `BLOCKED` also needs a note.
- **Files:** `updates-service` asks `media-service` to attach them before it saves. If `media-service` is down, posts with files get `503`, and posts without files still work.
- **Closed work:** posting or commenting returns `409` on a cancelled task or an archived project.
- **Offline posts:** `writtenAt` is when the person wrote the update. The server uses it for `workDate`, and rejects anything over 48 hours old or in the future. It allows for a phone clock that is up to 5 minutes fast.
- **Late arrivals:** an update older than the task's latest one is kept in the history but doesn't change its status.
- **Collections:** `threadEntries` (updates and comments together, with file IDs inside), `taskCopies`, `projectCopies`, `personCopies`, `organisationCopies`

### 5.6 location-service

Consent, sharing state and positions. It publishes nothing to Kafka.

| Method | Path | Purpose | Who |
|---|---|---|---|
| GET | `/v1/location/me` | My consent, sharing state and last sent time | Self |
| POST | `/v1/location/consent` | Record "Allow" or "Not now" | Self |
| PUT | `/v1/location/sharing` | Turn sharing on or off | Self |
| POST | `/v1/location/pings` | Send a batch of positions | Self |
| GET | `/v1/location/team?projectId=` | Team map and list | Manager (team), admin |
| GET | `/v1/location/people/{personId}` | One person's latest position | Manager (team), admin |
| DELETE | `/v1/location/me/history` | Delete my location history | Self |

```http
POST /v1/location/consent
{ "choice": "ALLOWED", "textVersion": "2026-12" }

200 OK
{
  "consent": "ALLOWED",
  "consentTextVersion": "2026-12",
  "sharing": true,
  "state": "NO_POSITION",
  "sharingUntil": "2026-12-23T13:00:00Z",
  "lastSentAt": null,
  "manager": { "id": "0198e0...", "name": "Meera Joshi" }
}
```

`GET /v1/location/me` and `PUT /v1/location/sharing` (`{ "on": false }`) reply in the same format. The other choice is `DECLINED`.

```http
POST /v1/location/pings
{
  "pings": [
    { "lat": 18.5308, "lng": 73.8475, "accuracyMetres": 18, "recordedAt": "2026-12-23T05:10:00Z" }
  ]
}

202 Accepted
{ "accepted": 1, "discarded": 0, "sharingUntil": "2026-12-23T13:00:00Z" }
```

```http
GET /v1/location/team

200 OK
{
  "sharing": 5,
  "total": 6,
  "people": [
    { "id": "0198e6...", "name": "Priya Menon", "state": "OFF", "changedAt": "2026-12-23T04:05:00Z" },
    { "id": "0198e1...", "name": "Rohan Deshmukh", "state": "SHARING", "area": "Shivajinagar", "city": "Pune",
      "lat": 18.5308, "lng": 73.8475, "accuracyMetres": 18, "updatedAt": "2026-12-23T05:10:00Z" }
  ]
}
```

| `state` | Meaning |
|---|---|
| `SHARING` | There is a position. `updatedAt` tells how old it is |
| `NO_POSITION` | Sharing is on, but the phone hasn't sent anything today |
| `OFF` | Turned off, or never allowed |
| `OUTSIDE_WORK_HOURS` | Nobody's position is shown outside work hours or on days off |

**What is kept**

- **Work hours are enforced on the server.** Positions recorded outside work hours, on weekends, holidays or leave, without consent or while sharing was off are discarded, whatever the app sends.
- **Batches:** up to 300 positions, at most 24 hours old. Only positions newer than the last one kept are accepted, so a batch can safely be sent twice. The app can forget everything it has sent, whatever the reply says.
- **Live positions** sit in Redis and expire when work ends. **History** is stored in a MongoDB time series collection, which deletes positions after 30 days.
- **Nothing in the app reads the history yet.** Set `LOCATION_KEEP_HISTORY=false` to stop storing it, see [section 14](#14-decisions).

**Choices**

- **Consent:** each choice is recorded with its time and the version of the text shown. Allowing turns sharing on. Agreeing to a newer text doesn't turn it back on for someone who had turned it off.
- **Turning sharing off** hides the person's position at once.
- **Declining, or withdrawing consent,** also deletes the history. So does deactivating someone.

**Who looks**

- **Every look is recorded** in `accessLogs` before the position is shown: one entry per viewer and hour, with who was seen, how often, and the first and last time.
- **Area names** are looked up only when someone looks, once per position, and only for lists of up to 50 people, because each lookup costs money. Names that take over 2 seconds are left out and appear at the next refresh.
- **Google gets the coordinates** but not whose they are.

**Load and limits**

- **Frequency:** every 2 minutes while moving, less often when still. At 5,000 people that is at most about 42 pings a second and 1.35 million positions a day, which MongoDB can handle.
- **New leave** can take up to about 15 minutes to arrive, because Microsoft is asked every 15 minutes. Positions sent before that stay in the history.
- **Collections:** `sharingStates` (current choice and switch), `consentRecords`, `positions` (time series), `accessLogs`, `personCopies`, `organisationCopies`, `projectCopies`, `daysOffCopies`

### 5.7 media-service

Files go straight from the phone to S3, not through the Java services.

| Method | Path | Purpose | Who |
|---|---|---|---|
| POST | `/v1/files` | Get an upload link | Project member |
| POST | `/v1/files/{fileId}/complete` | Check the uploaded file, and reply with the result | Uploader |
| GET | `/v1/files/{fileId}` | File details and scan status | Member, manager, admin |
| GET | `/v1/files/{fileId}/link` | Get a 5-minute download link | Member, manager, admin |
| DELETE | `/v1/files/{fileId}` | Delete a file not yet attached | Uploader |
| POST | `/internal/files/claim` | Attach files to an update or comment | Internal: updates |

```http
POST /v1/files
{ "projectId": "0198d1...", "name": "rack-e.jpg", "contentType": "image/jpeg", "sizeBytes": 842113 }

201 Created
{
  "id": "0198f5...",
  "uploadUrl": "https://...",
  "uploadHeaders": { "Content-Type": "image/jpeg" },
  "expiresInSeconds": 300
}
```

```http
POST /v1/files/0198f5.../complete

200 OK
{ "id": "0198f5...", "name": "rack-e.jpg", "contentType": "image/jpeg", "sizeBytes": 842113, "status": "READY" }
```

- **Uploading:** the app sends the file to `uploadUrl` with `PUT` and exactly the `uploadHeaders`. S3 refuses a different type or size.

- **Limits:** JPEG, PNG, HEIC or PDF, up to 10 MB each.
- **Status:** `WAITING`, `SCANNING`, `READY` or `REJECTED`. Only `READY` files can be attached or downloaded. A rejected file has a `problem`: `VIRUS_FOUND` or `NOT_WHAT_IT_CLAIMS`.
- **Photo location data:** removed before the file becomes `READY`, because phones often embed GPS coordinates. The picture itself isn't changed.
- **Who can see a file:** only the uploader until it is attached, then everyone who can see the project. A file can be attached once.
- **Clean-up:** files never attached are deleted after 24 hours, and files of a deleted comment within a minute or two. An S3 lifecycle rule should also expire everything under `uploads/` after a day.
- **Collections:** `files`, `projectCopies`, `personCopies`, `organisationCopies`

### 5.8 notification-service

Turns events into inbox alerts and push messages, and sends invites and reminders.

| Method | Path | Purpose | Who |
|---|---|---|---|
| GET | `/v1/notifications` | My alerts, with unread count | Self |
| POST | `/v1/notifications/{notificationId}/read` | Mark one as read | Self |
| POST | `/v1/notifications/read-all` | Mark all as read | Self |
| GET | `/v1/notifications/preferences` | My alert settings | Self |
| PUT | `/v1/notifications/preferences` | Change them | Self |
| PUT | `/v1/notifications/devices/{deviceId}` | Register a phone for push | Self |
| DELETE | `/v1/notifications/devices/{deviceId}` | Stop push on a phone | Self |
| POST | `/v1/notifications/reminders` | Remind people to post | Manager (team), admin |

```http
GET /v1/notifications

200 OK
{
  "items": [
    {
      "id": "0198f8...",
      "topic": "UPDATES",
      "actor": { "id": "0198e3...", "name": "Farhan Shaikh" },
      "title": "is blocked",
      "body": "Install network at dock office: Cable delivery hasn't arrived.",
      "task": { "id": "0198f2...", "name": "Install network at dock office" },
      "project": { "id": "0198d1...", "name": "Warehouse move" },
      "createdAt": "2026-12-23T04:12:01Z",
      "read": false
    }
  ],
  "unreadCount": 3,
  "nextCursor": null
}
```

`title` follows the actor's name on screen. The daily reminder has no `actor`.

```http
POST /v1/notifications/reminders
{ "personIds": ["0198e5...", "0198e6..."] }

202 Accepted
{ "sent": 2, "skipped": 0 }
```

| Trigger | Who is told | How |
|---|---|---|
| Person added | That person | SMS |
| Task assigned or reassigned | New assignee, and the previous one if there was one | Inbox, push |
| Due date changed | Assignee | Inbox, push |
| Update posted | The author's manager, the project's manager and people on the task | Inbox, plus push if blocked |
| Comment added | People on the task | Inbox, push |
| Daily reminder, 10:00 am | People with tasks still to update | Inbox, push |

- **People on the task:** its assignee, its creator, and anyone who has posted or commented on it. People who can no longer see the project are left out.
- **Daily reminder:** sent at the organisation's reminder time. The service finds open tasks without an update today in its own copies, and records each reminder so nobody gets two. Nobody is reminded on a weekend, a holiday or their leave.
- **Manual reminders:** limited to one per person per hour, and skipped for people on leave. If anyone in the list is outside the caller's team, nobody is reminded and the reply is `403`.
- **Settings:** people can turn off push for `tasks`, `updates`, `comments` or `reminders`. Alerts always reach the inbox.
- **Sending:** push and SMS wait in `deliveries` and are retried with growing pauses, push for up to 6 hours and invites for 24. In rare cases one may arrive twice.
- **Teams:** people can set `teams` to `true` to also get the alerts there that they get as push. It is off by default, and `calendar-service` sends them.
- **Deleted comments:** their alerts are removed from the inbox.
- **Phones:** push stops when the person signs out on that phone, or after 60 days without the app registering again.
- **Nobody is alerted about their own action.**
- **Collections:** `notifications`, `deliveries`, `devices`, `preferences`, `reminderLogs`, `taskCopies`, `personCopies`, `projectCopies`, `organisationCopies`, `daysOffCopies`

### 5.9 dashboard-service

Read-only summaries built from Kafka events, so Team today loads with one fast query.

| Method | Path | Purpose | Who |
|---|---|---|---|
| GET | `/v1/dashboard/team-today?projectId=` | Counts, blocked items, who hasn't posted | Manager (team), admin |
| GET | `/v1/dashboard/people/{personId}?date=` | One person's tasks and posts for a day | Self, manager (team), admin |

```http
GET /v1/dashboard/team-today

200 OK
{
  "date": "2026-12-23",
  "teamSize": 6,
  "peoplePosted": 4,
  "peopleNotPosted": 2,
  "peopleWithoutTasks": 0,
  "peopleOff": 0,
  "blockedTasks": 1,
  "onLeave": [],
  "blocked": [
    { "task": { "id": "0198f2...", "name": "Install network at dock office" },
      "project": { "id": "0198d1...", "name": "Warehouse move" },
      "person": { "id": "0198e3...", "name": "Farhan Shaikh" },
      "postedBy": { "id": "0198e3...", "name": "Farhan Shaikh" },
      "note": "Cable delivery hasn't arrived. The vendor now says tomorrow.",
      "writtenAt": "2026-12-23T04:12:00Z",
      "postedAt": "2026-12-23T04:12:01Z" }
  ],
  "notPosted": [
    { "id": "0198e6...", "name": "Priya Menon", "lastUpdateDate": "2026-12-22" },
    { "id": "0198e5...", "name": "Vikram Patil", "lastUpdateDate": "2026-12-22" }
  ]
}
```

```http
GET /v1/dashboard/people/0198e1...

200 OK
{
  "person": { "id": "0198e1...", "name": "Rohan Deshmukh" },
  "date": "2026-12-23",
  "total": 4,
  "updated": 2,
  "tasks": [
    { "task": { "id": "0198f1...", "name": "Test barcode scanners at dock 3" },
      "project": { "id": "0198d1...", "name": "Warehouse move" },
      "status": "ON_TRACK",
      "dueDate": "2026-12-23",
      "update": { "id": "0198f6...", "note": "8 of 12 scanners tested.",
                  "writtenAt": "2026-12-23T04:45:00Z", "postedAt": "2026-12-23T04:45:03Z" } }
  ]
}
```

- **Counting rule:** each person is in exactly one of the four "people" counts. Someone who posts twice counts once.
- **Not posted:** only people with open tasks who work today. Others are in `peopleWithoutTasks` or `peopleOff`, so nobody is chased for no reason. Weekends, holidays and leave all count as `peopleOff`, unless the person posted anyway.
- **On leave:** `onLeave` names the people in `peopleOff` who are on leave.
- **Team:** a manager's own reports, or everyone else for an admin. With `projectId`, only people on that project, and only their work in it.
- **Blocked:** every task that is blocked now, even if it was reported on an earlier day. `person` has the task now, and `postedBy` said it is blocked. They differ after a reassignment.
- **Long lists:** `blocked`, `notPosted` and `onLeave` stop at 200, which is also the most people one reminder can go to. The counts are always complete.
- **Earlier days:** Employee detail shows only the tasks the person posted on, and `total` is `null`, because which tasks were open that day isn't stored.
- **Freshness:** normally a second or two behind.
- **Rebuilding:** starting with an empty database, the service rebuilds itself from Kafka, but only with the last 30 days of updates. Back up its database like the others.
- **Collections:** `dayPosts` (the latest update per person, task and day), `taskCopies`, `personCopies`, `projectCopies`, `organisationCopies`, `daysOffCopies`

### 5.10 calendar-service

Knows on which days people don't work: company holidays, which an admin enters, and leave, which it reads from Microsoft 365. It is the only service that talks to Microsoft. [Section 13](#13-microsoft-365-and-teams) explains how.

| Method | Path | Purpose | Who |
|---|---|---|---|
| GET | `/v1/holidays?year=` | Company holidays | Signed in |
| PUT | `/v1/holidays/{date}` | Add or rename a holiday | Admin |
| DELETE | `/v1/holidays/{date}` | Remove a holiday | Admin |
| GET | `/v1/integrations/microsoft` | Connection status, last sync, people not found | Admin |
| POST | `/v1/integrations/microsoft` | Start connecting | Admin |
| GET | `/v1/integrations/microsoft/callback` | Where Microsoft sends the browser back to | Public |
| POST | `/v1/integrations/microsoft/finish` | Finish connecting | The admin who started |
| DELETE | `/v1/integrations/microsoft` | Disconnect, and forget all leave | Admin |
| POST | `/internal/teams-alerts` | Send one alert in Teams | Internal: notification |

```http
PUT /v1/holidays/2027-01-26
{ "name": "Republic Day" }

200 OK
{ "date": "2027-01-26", "name": "Republic Day" }
```

```http
GET /v1/integrations/microsoft

200 OK
{
  "available": true,
  "connected": true,
  "connectedBy": { "id": "0198e9...", "name": "Sameer Khanna" },
  "connectedAt": "2026-12-20T06:10:00Z",
  "lastSyncAt": "2026-12-23T04:30:00Z",
  "problem": null,
  "outlook": "WORKING",
  "shifts": "NOT_USED",
  "peopleFound": 41,
  "peopleNotFound": [{ "id": "0198e5...", "name": "Vikram Patil" }],
  "peopleWithoutWorkEmail": 3,
  "teamsAlerts": false
}
```

- **Only whole days count.** A day is leave when it covers all of the organisation's work hours. After half a day off, the person is still expected to post and their location is shared as usual.
- **`problem`** is `ACCESS_REMOVED`, `NOT_ALLOWED` or `NOT_ANSWERING`. The leave known before then stays as it was, and the service keeps trying.
- **`outlook` and `shifts`** are `WORKING`, `NOT_ALLOWED` (that permission wasn't approved) or `NOT_USED`. One of the two is enough.
- **Without Microsoft 365** (`available` is `false`), holidays still work.
- **Collections:** `holidays`, `connections`, `connectAttempts`, `personDays`, `personCopies`, `organisationCopies`

---

## 6. MongoDB design

### How data is grouped

| Data | Stored as | Why |
|---|---|---|
| Project members | A list inside each project | Always read with the project, and the list stays small |
| Work hours | Inside the organisation | One set per organisation |
| Holidays, someone's leave | One document per organisation or person, with a list of dates | Always replaced as a whole |
| Updates and comments | One `threadEntries` collection with a `kind` field | A task's thread loads with one query |
| Attached files | File IDs inside the update or comment | Never read on their own |
| Tasks | Their own collection | They keep growing, and are searched by person, project and date |
| Alerts, positions | Their own collections | They grow without limit, so they must not sit inside another document |

Example project:

```json
{
  "_id": "0198d1...",
  "organisationId": "0198c0...",
  "name": "Warehouse move",
  "managerId": "0198e0...",
  "status": "ACTIVE",
  "members": [
    { "personId": "0198e1...", "addedAt": "2026-12-01T05:00:00Z" },
    { "personId": "0198e3...", "addedAt": "2026-12-01T05:00:00Z" }
  ],
  "version": 4,
  "schemaVersion": 1
}
```

### Main indexes

| Collection | Index | Used for |
|---|---|---|
| `people` | `phoneHash`, unique | Sign-in, and blocking duplicate numbers |
| `people` | `organisationId, managerId, nameLower` | Team list and name search |
| `projects` | `organisationId, members.personId` | My projects |
| `projects` | `organisationId, managerId` | Projects a manager runs |
| `tasks` | `organisationId, assigneeId, status, dueDate` | My tasks |
| `tasks` | `organisationId, projectId, status` | Tasks and counts per project |
| `threadEntries` | `organisationId, taskId, _id` | Task thread |
| `threadEntries` | `organisationId, personId, workDate, _id` | My updates, a manager's team feed |
| `threadEntries` | `organisationId, workDate, _id` | An admin's feed |
| `files` | `claimId, createdAt` | Finding files never attached |
| `notifications` | `personId, _id` | Alerts inbox |
| `notifications` | `personId, readAt` | Unread count |
| `deliveries` | `nextAttemptAt` | The next message to send |
| `accessLogs` | `personIds, lastAt` | Who looked at someone's location |
| `consentRecords` | `personId, at` | What someone agreed to, and when |
| `taskCopies` in notification | `organisationId, status, assigneeId` | Who to remind |
| `dayPosts` | `organisationId, workDate, personId, projectId` | Who posted today |
| `dayPosts` | `organisationId, personId, workDate` | One person's day, and their last update |
| `dayPosts` | `taskId, writtenAt` | Why a task is blocked |
| `taskCopies` in dashboard | `organisationId, status, assigneeId, projectId` | Who has open tasks, and what is blocked |

IDs are UUIDv7, so sorting by `_id` is sorting by time.

Name search matches the start of the name. Matching any part of it needs Atlas Search.

### Shared collections

| Collection | In | Purpose | Deleted after |
|---|---|---|---|
| `outbox` | identity, people, work, updates, calendar | Events waiting for Kafka | 7 days |
| `processedEvents` | Every service that reads Kafka | Skips duplicate events | 45 days |
| `idempotencyKeys` | Every service with creating `POST` calls | Skips repeated requests | 3 days |

MongoDB removes these, and data past its retention period, using TTL (automatic expiry).

### Rules to follow

1. **Run MongoDB as a replica set everywhere, including on laptops.** Transactions and Debezium both need it.
2. **Set up `MongoTransactionManager` yourself.** Without it, Spring runs `@Transactional` methods with no transaction and gives no error, which would break the outbox. Add a test that forces a rollback.
3. **Write with `majority` write concern**, so a confirmed update survives a server failure.
4. **Validate documents in the database.** MongoDB doesn't enforce a structure by default, so add a JSON Schema validator to each collection. The exception is `positions`, as time series collections don't support validators; check those in the service.
5. **Use `@Version` on editable documents.** This is what backs the `If-Match` check.
6. **Local copies ignore older versions.** Each copy stores the source's version number, so replaying old events does no harm.
7. **Write positions outside transactions.** MongoDB doesn't allow time series writes inside one.

---

## 7. Kafka events

### Topics

| Topic | Key | Published by | Used by | Keeps |
|---|---|---|---|---|
| `people.person.v1` | `personId` | people | identity, work, updates, location, media, notification, dashboard, calendar | Latest per key |
| `people.organisation.v1` | `organisationId` | people | work, updates, location, media, notification, dashboard, calendar | Latest per key |
| `work.project.v1` | `projectId` | work | people, updates, location, media, notification, dashboard | Latest per key |
| `work.task.v1` | `taskId` | work | updates, notification, dashboard | Latest per key |
| `updates.thread.v1` | `taskId` | updates | work, media, notification, dashboard | 30 days |
| `identity.session.v1` | `personId` | identity | notification | 30 days |
| `calendar.day-off.v1` | `personId` or `organisationId` | calendar | location, notification, dashboard | Latest per key |

Each consumer also has a dead-letter topic, such as `notification.work.task.v1.dlt`.

- **Partitions:** start with 6 per topic and 3 replicas. Events with the same key stay in order.
- **"Latest per key" topics** use log compaction with a 7-day minimum delay. Each event carries the full current record, so a new service can build its copy by reading from the start.

### Event types

| Topic | `type` values |
|---|---|
| `people.person.v1` | `PERSON_INVITED`, `PERSON_ACTIVATED`, `PERSON_CHANGED`, `PERSON_DEACTIVATED` |
| `people.organisation.v1` | `ORGANISATION_CHANGED` |
| `work.project.v1` | `PROJECT_CREATED`, `PROJECT_CHANGED`, `MEMBERS_CHANGED`, `PROJECT_ARCHIVED` |
| `work.task.v1` | `TASK_CREATED`, `TASK_ASSIGNED` (includes the previous assignee), `TASK_DUE_DATE_CHANGED`, `TASK_CHANGED`, `TASK_CANCELLED` |
| `updates.thread.v1` | `UPDATE_POSTED`, `COMMENT_ADDED`, `COMMENT_DELETED` |
| `identity.session.v1` | `SESSION_ENDED` |
| `calendar.day-off.v1` | `PERSON_DAYS_OFF_CHANGED`, `HOLIDAYS_CHANGED` (the whole organisation). Both carry only dates |

### Event format

```json
{
  "eventId": "0198f6b1-...",
  "type": "UPDATE_POSTED",
  "occurredAt": "2026-12-23T04:45:03Z",
  "organisationId": "0198c0...",
  "actorId": "0198e1...",
  "data": {
    "entryId": "0198f6...",
    "taskId": "0198f1...",
    "projectId": "0198d1...",
    "status": "ON_TRACK",
    "workDate": "2026-12-23",
    "writtenAt": "2026-12-23T04:45:00Z",
    "text": "8 of 12 scanners tested.",
    "fileIds": []
  }
}
```

### Reliability rules

1. **Outbox pattern.** A service saves its data and the event in one database transaction. Debezium then reads the `outbox` collection and publishes to Kafka, so a crash can't save one without the other. Use Debezium's MongoDB outbox router (`MongoEventRouter`); the standard one is for relational databases.
2. **Consumers expect duplicates.** Each one records `eventId` in `processedEvents` in the same transaction as its own change, and skips events it has already seen.
3. **Failures retry, then move aside.** After several retries with growing delays, for up to a minute, the event goes to the dead-letter topic and raises an alert. Events behind it on the same partition wait until then.
4. **Changes stay compatible.** Adding optional fields is fine. Breaking changes need a new topic, such as `work.task.v2`.

---

## 8. Key flows

### Sign in

```mermaid
sequenceDiagram
    participant App
    participant Identity as identity-service
    participant People as people-service
    participant SMS as SMS provider

    App->>Identity: POST /v1/auth/otp
    Identity->>People: Look up phone (internal)
    People-->>Identity: Person and role
    Identity->>SMS: Send code
    Identity-->>App: 202 with challengeId
    App->>Identity: POST /v1/auth/token
    Identity->>People: Activate, first sign-in only (internal)
    Identity-->>App: Tokens and role
    Note over App: Employee opens My tasks, manager opens Team today
```

### Post an update

```mermaid
sequenceDiagram
    participant App
    participant Updates as updates-service
    participant Kafka
    participant Work as work-service
    participant Dash as dashboard-service
    participant Notif as notification-service

    App->>Updates: POST /v1/updates
    Updates->>Updates: Save update and outbox entry
    Updates-->>App: 201 with new status
    Updates->>Kafka: UPDATE_POSTED (through Debezium)
    Kafka->>Work: Set task status
    Kafka->>Dash: Refresh team summary
    Kafka->>Notif: Alert manager and people on the task
```

The task list can lag by a second or two after posting. The app should show the status from the `201` reply straight away.

---

## 9. Screen to API map

| Screen | Calls |
|---|---|
| Sign in | `POST /v1/auth/otp`, `POST /v1/auth/token` (needs a code entry screen, missing from the mockup) |
| Location consent | `POST /v1/location/consent` |
| Project list | `GET /v1/projects` |
| New project | `GET /v1/people`, `POST /v1/projects` |
| My tasks | `GET /v1/tasks?assigneeId=me`, `GET /v1/location/me` |
| Add update | `GET /v1/tasks?assigneeId=me`, `POST /v1/files`, `POST /v1/updates` |
| Task and comments | `GET /v1/tasks/{taskId}`, `GET /v1/threads/{taskId}`, `POST /v1/threads/{taskId}/comments` |
| My updates | `GET /v1/updates?personId=me` |
| Profile and location | `GET /v1/people/me`, `GET /v1/location/me`, `PUT /v1/location/sharing`, `POST /v1/auth/logout` |
| Team today | `GET /v1/dashboard/team-today`, `POST /v1/notifications/reminders` |
| Daily updates | `GET /v1/updates?date=` |
| Employee detail | `GET /v1/people/{personId}`, `GET /v1/dashboard/people/{personId}`, `GET /v1/location/people/{personId}` |
| Team location | `GET /v1/location/team` |
| Filter by project, Choose project | `GET /v1/projects?q=` |
| New task | `GET /v1/projects`, `GET /v1/projects/{projectId}/members`, `POST /v1/tasks` |
| Notifications | `GET /v1/notifications`, `POST /v1/notifications/read-all` |
| People | `GET /v1/people` |
| Add person | `GET /v1/people?role=MANAGER`, `GET /v1/projects`, `POST /v1/people` |
| Holidays, Microsoft 365 (missing from the mockup) | `GET /v1/holidays`, `PUT /v1/holidays/{date}`, `GET /v1/integrations/microsoft`, `POST /v1/integrations/microsoft`, `POST /v1/integrations/microsoft/finish` |

The project list also shows member initials and updates today. `work-service` returns both, counting updates from `updates.thread.v1`.

### Changes the mockup needs

| Screen | Change |
|---|---|
| Projects, Choose project | Hide "New project" and "Create new project" from employees |
| Manager's menu | Add a way to reach Projects, so managers can create one |
| Add person | For managers, hide the role and "Reports to" fields, since both are fixed |
| New task | List every member of the project under "Assign to" |
| Task and comments | Add a "Reassign" action |
| Location consent | "After work and on days off" is true only for whole days off that the app knows about. Say so, or explain how to turn sharing off |
| Add person | Add an optional work email |
| Admin's menu | Add screens for holidays and for connecting Microsoft 365. The app must open for `dailyupdates://microsoft` links |
| Team today | Show "On leave" next to names |
| Alert settings | Add a switch for alerts in Teams, if you use them |

---

## 10. Security and privacy

**Access**

- Access tokens last 10 minutes and carry the person, organisation, role and session.
- Deactivating someone ends their sessions and blocks existing tokens at the gateway.
- Every document has an `organisationId`, and every query filters on it.
- Internal calls use short-lived service tokens, and each internal endpoint accepts only the services that need it. Kubernetes network policies allow only the expected callers.
- Data is encrypted in transit and at rest. Phone numbers and work emails are also encrypted by the app before they are saved, with a separate keyed hash for lookups.

**Location data**

- Store each consent choice with its time and the version of the text shown.
- Log every time a manager or admin views someone's location.
- Never write coordinates, phone numbers or sign-in codes to logs or traces.

**Leave**

- Only the dates are stored and published. The reason and the calendar entry's title are never stored or logged.
- Microsoft's secret exists only in `calendar-service`. The permission it uses can read when everyone in the company is busy, so treat that secret with care.

**Suggested retention**

| Data | Keep for |
|---|---|
| Location history | 30 days |
| Alerts | 90 days |
| Leave | From yesterday until 30 days ahead. Older dates disappear at the next sync |
| Location view log | 1 year |
| Consent records | Not deleted automatically, as proof of consent |
| Updates, comments, tasks | As long as the organisation uses the app |

**Indian privacy law:** the DPDP Rules were notified in November 2025, and most duties on consent notices, retention and breach reporting are due to start around May 2027. Get legal advice on employee location tracking before launch, including whether consent is the right legal basis.

---

## 11. Running it

### Repository layout

```text
daily-updates-backend/
├── services/
│   ├── api-gateway/
│   ├── identity-service/
│   ├── people-service/
│   ├── work-service/
│   ├── updates-service/
│   ├── location-service/
│   ├── media-service/
│   ├── notification-service/
│   ├── dashboard-service/
│   └── calendar-service/
├── libs/
│   ├── common-mongo/        # transactions, collection setup
│   ├── common-security/     # token checks, permission rules
│   ├── common-web/          # errors, paging, idempotency
│   ├── common-events/       # event format, outbox, duplicate check
│   ├── common-directory/    # local copies of people and projects, working days
│   ├── common-clients/      # calls to other services, SMS
│   └── common-test/         # test databases, tokens, contract checks
├── contracts/
│   ├── openapi/             # one file per service
│   └── events/              # JSON Schema per event
├── docs/                    # this design, the mobile mockup, trying the API with curl
├── scripts/                 # run locally, smoke test
├── deploy/
│   ├── helm/                # the services with their connectors and alerts, and the platform around them
│   ├── environments/        # how staging and production differ
│   ├── terraform/           # AWS and MongoDB Atlas
│   └── bootstrap.sh         # installs Argo CD in a new cluster
├── Dockerfile               # one for all services
├── .github/workflows/       # checks, images, releases
└── compose.yaml             # MongoDB replica set, Kafka, Debezium, Redis, S3-compatible storage
```

Inside each service, use `api`, `application`, `domain` and `infrastructure` packages. Keep shared libraries free of business logic, or the services will have to be released together.

### Production basics

- **Copies:** run at least 2 of each service, across two availability zones. Run MongoDB as three nodes in three zones.
- **Health:** use Spring Actuator readiness and liveness checks, with graceful shutdown.
- **Timeouts:** 2 seconds for internal calls and 5 for outside ones, or 15 for reading leave and for alerts in Teams. Retry only calls that are safe to repeat.
- **Releases:** merging to `main` updates staging. Someone then starts and approves the release to production. Argo CD installs what is in Git, and undoes changes made by hand.
- **Network:** MongoDB, Kafka and Redis can be reached only from inside the cluster. Only paths under `/v1` can be reached from the internet.
- **Backups:** turn on continuous backup in MongoDB Atlas and test a restore every quarter.

### Alerts to set up first

| Alert | Why it matters |
|---|---|
| Sign-in codes failing or slow | Nobody can sign in |
| Kafka consumer lag over 60 seconds | Dashboards and alerts are out of date |
| Any message in a dead-letter topic | An event wasn't processed |
| Debezium falling behind | It reads MongoDB's change log (oplog), which only goes back so far. Keep at least 72 hours, and alert at 1 hour behind |
| Error rate over 1% on any service | Users are seeing failures |

### If something is down

| Down | What still works |
|---|---|
| Kafka | Posting and commenting. Events wait in the outbox |
| `dashboard-service` | Everything except Team today and Employee detail |
| `media-service` or S3 | Posting and commenting without files |
| Google Maps | Positions are still saved, but the map and area names are missing |
| Firebase | Alerts still appear in the inbox |
| Microsoft 365 or `calendar-service` | Everything. New leave arrives later, and the leave known before still counts |
| SMS provider | Anyone already signed in |

---

## 12. Build phases

The backend was built in five phases, followed by the hosting setup. All of it is in [daily-updates-backend](../README.md).

| Phase | Services added | Result | Status |
|---|---|---|---|
| [1](#phase-1-sign-in-people-projects-and-tasks) | `api-gateway`, `identity-service`, `people-service`, `work-service` | People sign in and see their tasks | Built |
| [2](#phase-2-updates-files-and-alerts) | `updates-service`, `media-service`, `notification-service` | Staff post updates and managers get alerts | Built |
| [3](#phase-3-the-managers-dashboard) | `dashboard-service` | Team today works | Built |
| [4](#phase-4-location) | `location-service` | Team map works | Built |
| [5](#phase-5-holidays-leave-and-microsoft-365) | `calendar-service` | Holidays and leave are handled | Built, not yet tried with a real Microsoft 365 |
| [Hosting](#hosting-setup) | None | Can be installed on AWS | Written, not yet run on AWS |

Location came after the core features because it carries the most legal and app store review risk, and the rest is useful without it.

### Phase 1: sign-in, people, projects and tasks

| Area | What was built |
|---|---|
| Sign-in | A code by SMS, access and refresh tokens, a list of signed-in devices, signing out |
| Gateway | Token checks, rate limits, blocking ended sessions at once |
| People | Adding, changing, inviting and deactivating people, with the roles employee, manager and admin. The first admin is created at first start |
| Organisation | Work hours, working days, time zone and reminder time |
| Projects | Creating, editing and archiving projects, and managing their members. Managers can create projects |
| Tasks | Creating, assigning, reassigning, editing and cancelling tasks. Any project member can give a task to another member |
| Foundations | Shared libraries, permission rules in one place, MongoDB transactions, events through the outbox, Debezium and Kafka, and a contract for each event |

Details: [5.1](#51-api-gateway) to [5.4](#54-work-service), [Kafka events](#7-kafka-events).

### Phase 2: updates, files and alerts

| Area | What was built |
|---|---|
| Daily updates | Posting with a status, note and files, also up to 48 hours late from a phone that was offline. The update changes the task's status |
| Reading updates | My updates by date, and the team feed for managers |
| Comments | One thread per task, with updates and comments together |
| Files | Direct upload to storage, virus scan, removal of location data from photos, short-lived download links |
| Alerts | An inbox with unread count, push messages, and settings for what is pushed |
| Reminders | One each day at the organisation's reminder time, and ones a manager sends |
| Invitations | An SMS when someone is added |

Details: [5.5](#55-updates-service), [5.7](#57-media-service), [5.8](#58-notification-service).

### Phase 3: the manager's dashboard

| Area | What was built |
|---|---|
| Team today | Who posted, who didn't, who has no tasks and who is off, for the whole team or one project |
| Blocked work | Every blocked task, with the reason and who reported it |
| Employee detail | One person's tasks and updates for a day |

It answers from its own copy of the data, built from Kafka events. Details: [5.9](#59-dashboard-service).

### Phase 4: location

| Area | What was built |
|---|---|
| Consent | Allowing or declining, recorded with the time and version of the text shown |
| Sharing | A switch each person controls. Positions outside work hours are discarded on the server |
| Team map | The latest position and area name of each person, for their manager and admins |
| Privacy | A record of everyone who looks, history deleted after 30 days, and a way for people to delete their own |

Details: [5.6](#56-location-service).

### Phase 5: holidays, leave and Microsoft 365

| Area | What was built |
|---|---|
| Holidays | A list kept by an admin |
| Leave | Read every 15 minutes from Outlook and Teams Shifts. Only whole days count, and only dates are stored |
| Connecting | An admin connects the company's Microsoft 365, and can see its status and disconnect it |
| Work email | An optional field on each person, used to find them in Microsoft 365 |
| Alerts in Teams | Optional for each person. Needs a Teams app, which isn't built |
| Changes to earlier services | Location isn't shared on days off, reminders are skipped, and the dashboard shows who is on leave |

Details: [5.10](#510-calendar-service), [Microsoft 365 and Teams](#13-microsoft-365-and-teams).

### Hosting setup

Built between phases 4 and 5, and extended for `calendar-service`.

| Area | What was built |
|---|---|
| Images | One Dockerfile for all services, and one for Debezium |
| Checks and releases | GitHub Actions tests each change, builds and scans the images, and updates staging. Production needs approval |
| Servers and databases | Terraform for AWS and MongoDB Atlas |
| Installation | Helm charts, installed and kept up to date by Argo CD |
| Monitoring | Metrics, and alerts by email |

Details: [Running it](#11-running-it), [deploy/README.md](../deploy/README.md).

### What is tested, and what isn't

**Tested on a developer's machine:** 169 automated tests, using real MongoDB, Kafka, Redis and S3-compatible storage. One is skipped, because it needs a real virus scanner. A smoke test walks through the main features with every service running. From phase 5 it covers holidays, but not Microsoft 365.

**Not tried yet:**

- AWS, MongoDB Atlas and GitHub Actions
- A real Microsoft 365 company. The tests use a stand-in
- Real SMS (MSG91), push (Firebase), Amazon S3 and Google Maps

### Still to do

- **Before launch:** register the SMS templates early, because this takes time and nobody can sign in without them. Get legal advice on location tracking.
- **Mobile app:** the [changes the mockup needs](#changes-the-mockup-needs).
- **Backend:** a way to enter leave for people without a Microsoft 365 account, and the Teams app if you want alerts there.
- **Decisions:** the [open questions](#still-open).

---

## 13. Microsoft 365 and Teams

Leave comes from Microsoft 365, so nobody has to enter it twice. `calendar-service` reads it and publishes the dates to Kafka.

```mermaid
flowchart LR
    admin["Holidays, entered by an admin"] --> cal["calendar-service"]
    outlook["Outlook calendar"] --> cal
    shifts["Teams Shifts"] --> cal
    cal --> kafka{{"Kafka: calendar.day-off.v1"}}
    kafka --> location["location-service"]
    kafka --> notif["notification-service"]
    kafka --> dash["dashboard-service"]
    notif --> cal
    cal --> teams["Teams alerts"]
```

| Service | On a day off |
|---|---|
| `location-service` | Discards the person's positions and shows none |
| `notification-service` | Sends that person no reminders |
| `dashboard-service` | Counts them in `peopleOff`, and names those on leave |

### Permissions

All are *application* permissions of Microsoft Graph, which work without anyone being signed in.

| Need | Microsoft Graph call | Permission |
|---|---|---|
| Find people by work email | `GET /users` | `User.ReadBasic.All` |
| Leave in Outlook ("Out of office") | [`POST /users/{id}/calendar/getSchedule`](https://learn.microsoft.com/graph/api/calendar-getschedule) | `Calendars.ReadBasic.All` |
| Leave in Teams Shifts | `GET /teams`, [`GET /teams/{id}/schedule/timesOff`](https://learn.microsoft.com/graph/api/schedule-list-timesoff) | `Team.ReadBasic.All`, `Schedule.Read.All` |
| Alerts in Teams | [`POST /users/{id}/teamwork/sendActivityNotification`](https://learn.microsoft.com/graph/api/userteamwork-sendactivitynotification) | `TeamsActivity.Send.User`, asked for by the Teams app itself |

### Connecting a company

```mermaid
sequenceDiagram
    participant App
    participant Cal as calendar-service
    participant MS as Microsoft

    App->>Cal: POST /v1/integrations/microsoft
    Cal-->>App: signInUrl
    App->>MS: Open it in the browser, approve access
    MS->>Cal: Browser comes back (callback)
    Cal->>MS: Browser goes on to the sign-in page
    MS->>Cal: Browser comes back with a code
    Cal-->>App: Browser opens the app with the code
    App->>Cal: POST /v1/integrations/microsoft/finish
    Cal->>MS: Exchange the code for a sign-in token
    Cal-->>App: Connected
```

- **Why the extra sign-in:** the approval page only returns the company's ID through the browser, where anyone could change it. Microsoft [warns against trusting it](https://learn.microsoft.com/entra/identity-platform/v2-admin-consent). The signed token from the sign-in proves which company it is.
- **Who can connect:** an admin of the app who is a Global Administrator or Privileged Role Administrator at Microsoft. Only the person who started can finish.
- **One to one:** a Microsoft company can belong to only one organisation in the app.

### Reading leave

- **Matching people:** by `workEmail`, which an admin adds to each person. It may be their mail address or the name they sign in with at Microsoft.
- **When:** every 15 minutes, from yesterday to 30 days ahead, and shortly after people are added or changed.
- **If Microsoft fails,** the leave known before stays. A person whose calendar can't be read keeps their earlier days.

### Alerts in Teams

These need a Teams app, which must be made separately and installed for each person. Until then, `teamsAlerts` is `false`. Setup steps are in the [README](../README.md#connect-microsoft-365).

---

## 14. Decisions

### Settled

| Decision | Answer |
|---|---|
| Database | MongoDB |
| Who can create projects | Managers and admins |
| Who can add people | Managers (employees, to their own team) and admins (any role) |
| Who a manager can add to a project | Only people from their own team |
| Who can sign in | Only people a manager or admin has added, with a phone code. There is no sign-up and no company single sign-on |
| How managers are created | By hand after deployment: the first admin adds them |
| Who can assign tasks | Any member of a project, to any other member |
| Holidays | A list kept by an admin |
| Leave | From Microsoft 365: Outlook, Teams Shifts or both. Half days don't count |

### Still open

| Question | Assumed here | Changes if different |
|---|---|---|
| Does every field worker have a Microsoft 365 account? | Yes | Anyone without one needs leave entered another way, for example by their manager. `calendar-service` can publish it the same way |
| Is leave recorded in Outlook, Teams Shifts or both? | Both are supported | Leave out the permissions for the one you don't use |
| One company or many? | Many, each fully separate | Little; `organisationId` can stay |
| Is location history needed at all? | Yes, kept for 30 days | Nothing shows it yet. Storing data without a use is hard to justify under privacy law, so either plan a use or set `LOCATION_KEEP_HISTORY=false` |
| How many people at launch? | Up to 5,000 | Kafka partitions and MongoDB cluster size |
