# Daily Updates backend

All five phases of the design in [ARCHITECTURE.md](docs/ARCHITECTURE.md): sign-in, people, projects, tasks, daily updates, files, alerts, the manager's dashboard, location sharing, holidays, and leave from Microsoft 365.

| Service | Port | Does |
|---|---|---|
| `api-gateway` | 8080 | The only way in. Checks tokens and limits request rates |
| `identity-service` | 8081 | Phone code sign-in, tokens, signed-in devices |
| `people-service` | 8082 | People, roles, work hours |
| `work-service` | 8083 | Projects, members, tasks |
| `updates-service` | 8084 | Daily updates, comments |
| `media-service` | 8085 | Photos and files: upload links, virus scan, removing location data |
| `notification-service` | 8086 | Alerts, push, SMS invitations, reminders |
| `dashboard-service` | 8087 | Team today, and one person's day |
| `location-service` | 8088 | Consent, sharing during work hours, the team map |
| `calendar-service` | 8089 | Company holidays, leave from Outlook and Teams Shifts, alerts in Teams |

## Run it on your machine

You need **Java 25** and **Docker** (allow about 4 GB of free space for images). Maven comes with the project.

```bash
docker compose up -d --wait       # MongoDB, Kafka, Redis, Debezium, file storage
scripts/run-local.sh              # builds and starts the ten services
scripts/register-connectors.sh    # connects the services to Kafka. Run again when a connector is added
scripts/smoke_test.py             # walks through the app from sign-in to deactivation
```

**Try the API:** open Swagger at <http://localhost:8080/swagger-ui.html>, or follow [docs/try-the-api.md](docs/try-the-api.md) for curl. `scripts/sign-in.sh` prints a token for either. Swagger is only on with the `local` profile.

Stop the services with `scripts/stop-local.sh`, and the rest with `docker compose down`.

No real SMS or push is sent locally. The first admin is `+915550100001`. Sign-in codes appear in `.run/identity-service.log`, and invitations and push messages in `.run/notification-service.log`.

Area names on the map are always "Shivajinagar", because Google isn't asked. There is no real virus scanner locally either. Only the harmless [EICAR test file](https://www.eicar.org/download-anti-malware-testfile/) is treated as a virus.

Microsoft 365 is off locally. Holidays work.

## Test it

```bash
./mvnw verify
```

The tests start real MongoDB, Kafka, Redis and S3-compatible storage in Docker. To use servers that are already running instead, set any of these:

```bash
TEST_MONGO_URI='mongodb://localhost:27117/?replicaSet=rs0' \
TEST_KAFKA=localhost:19092 \
TEST_REDIS_PORT=16379 \
TEST_S3_ENDPOINT=http://localhost:8333 \
./mvnw verify
```

**Use separate servers, not the ones from `compose.yaml`.** The tests leave events in Kafka that the running services would then try to process. Empty that Kafka now and then, because every run reads all the old events again and slows down.

One test needs a real ClamAV and is skipped unless `TEST_CLAMAV_PORT` is set.

## Find your way around

- `libs/common-security/.../Permissions.java`: every rule about who may do what
- `libs/common-events`: saving events (`Outbox`) and handling each one once (`EventInbox`)
- `libs/common-directory`: each service's local copies of people, projects and organisations, and who works on which day (`WorkCalendar`)
- `libs/common-clients`: calls to other services, and sending SMS
- `contracts/events`: the shape of each Kafka event. Tests check real events against these
- `contracts/openapi`: each service's API, the same as in Swagger. Refresh with `scripts/export-openapi.sh` while the services run
- `deploy`: everything about hosting. Start with its [README](deploy/README.md)
- `deploy/helm/daily-updates/connectors`: the connectors that move events from MongoDB to Kafka

Inside a service, `api` holds the controllers, `application` the rules, `domain` the data, and `infrastructure` everything that talks to the outside.

## Put it online

[deploy/README.md](deploy/README.md) has the steps for AWS. To build the image of one service yourself:

```bash
./mvnw -DskipTests package
docker build --build-arg SERVICE=work-service -t work-service .
```

After changing anything under `deploy`, run `scripts/check-deploy.sh`. It needs Docker, Helm and Terraform, but no cloud account.

## Settings for a real environment

On AWS, Terraform and the Helm chart set nearly all of these. You fill in only "Outside services" and "First start", in one place (see [deploy/README.md](deploy/README.md)). This list matters if you host it another way.

Never use the `local` profile outside your own machine, because its keys are public.

**All services**

| Variable | Used by | Notes |
|---|---|---|
| `MONGODB_URI` | all except the gateway | Include the service's own database name. Must be a replica set |
| `KAFKA_SERVERS` | all except the gateway | |
| `REDIS_HOST`, `REDIS_PORT` | gateway, identity, location | The gateway and identity must use the same Redis |
| `IDENTITY_URL` | all except identity | |
| `PEOPLE_URL` | gateway, identity, notification, calendar | |
| `CALENDAR_URL` | gateway, notification | |
| `MEDIA_URL` | gateway, updates | |
| `WORK_URL`, `UPDATES_URL`, `NOTIFICATION_URL`, `DASHBOARD_URL`, `LOCATION_URL` | gateway | |
| `TRUSTED_PROXIES` | gateway | How many load balancers sit in front. If this is wrong, sign-in limits apply to the wrong address |

**Secrets**

| Variable | Used by | Notes |
|---|---|---|
| `IDENTITY_ENCRYPTION_KEY`, `IDENTITY_HASH_KEY` | identity | Make each with `openssl rand -base64 32` |
| `PEOPLE_ENCRYPTION_KEY`, `PEOPLE_HASH_KEY` | people | Same. If you lose these, phone numbers and work emails can't be recovered |
| `UPDATES_SERVICE_SECRET` | identity, updates | Same command, and the same value in both services |
| `NOTIFICATION_SERVICE_SECRET` | identity, notification | Same command, and the same value in both services |
| `CALENDAR_SERVICE_SECRET` | identity, calendar | Same command, and the same value in both services |

**Outside services**

| Variable | Used by | Notes |
|---|---|---|
| `MSG91_AUTH_KEY` | identity, notification | |
| `MSG91_CODE_TEMPLATE_ID` | identity | The template needs one variable, named `code` |
| `MSG91_INVITE_TEMPLATE_ID` | notification | The template needs two variables, `name` and `organisation` |
| `FIREBASE_PROJECT_ID`, `FIREBASE_CREDENTIALS_FILE` | notification | The file is the service account's JSON. Leave it out to use Google's default credentials |
| `S3_BUCKET`, `AWS_REGION` | media | The region is `ap-south-1` if not set |
| `S3_ENDPOINT`, `S3_ACCESS_KEY`, `S3_SECRET_KEY` | media | Leave out on AWS, where the service uses its own role |
| `GOOGLE_MAPS_API_KEY` | location | Needs the Geocoding API. Limit the key to that API and to your servers |
| `LOCATION_KEEP_HISTORY` | location | `true` if not set. `false` stores only where people are now |
| `CLAMAV_HOST`, `CLAMAV_PORT` | media | The port is 3310 if not set |
| `MICROSOFT_CLIENT_ID`, `MICROSOFT_CLIENT_SECRET` | calendar | Leave empty to run without Microsoft 365. See [Connect Microsoft 365](#connect-microsoft-365) |
| `MICROSOFT_REDIRECT_URI` | calendar | `https://<your API>/v1/integrations/microsoft/callback`. The Helm chart sets it |
| `MICROSOFT_RETURN_TO` | calendar | Where admins land after signing in to Microsoft. For the web app: `https://<web app>/organisation/microsoft-365/return`. `dailyupdates://microsoft`, the phone app, if not set |
| `MICROSOFT_TENANT` | calendar | Your tenant ID, if the app registration is for one company only. Leave out otherwise |
| `MICROSOFT_TEAMS_APP_ID` | calendar | Leave empty to turn off alerts in Teams |

**First start**

| Variable | Used by | Notes |
|---|---|---|
| `FIRST_ORGANISATION_NAME`, `FIRST_ADMIN_NAME`, `FIRST_ADMIN_PHONE` | people | Used once, when the database is empty |

Also:

- Keep the S3 bucket private, and add a lifecycle rule that expires everything under `uploads/` after one day.
- Allow `PUT` requests with a `content-type` header from the web app's address in the bucket's CORS settings. Browsers send files straight to storage.
- Give each service's MongoDB user the `readWrite` and `dbAdmin` roles on its own database. It sets up its own collections when it starts.
- Set ClamAV's `StreamMaxLength` to at least 10 MB, the largest file people can upload.
- Keep `/actuator` and ports 8081 to 8089 off the public internet.

## Add managers after deployment

Nobody can sign up. Only people who have been added can sign in: the first admin adds managers, and managers add their own employees.

1. Set the three "First start" variables above before the first start. This creates the first admin.
2. Sign in as that admin. The code arrives by SMS:

   ```bash
   API=https://api.example.com
   curl -X POST $API/v1/auth/otp -H 'Content-Type: application/json' -d '{"phone": "+915550100001"}'
   curl -X POST $API/v1/auth/token -H 'Content-Type: application/json' \
     -d '{"challengeId": "<from the reply>", "code": "<from the SMS>", "deviceName": "Setup"}'
   ```

3. Add each manager, with a new `Idempotency-Key` every time. They get an SMS invitation and can sign in straight away:

   ```bash
   curl -X POST $API/v1/people -H "Authorization: Bearer <accessToken>" \
     -H "Idempotency-Key: $(uuidgen)" -H 'Content-Type: application/json' \
     -d '{"name": "Meera Joshi", "phone": "+915550107736", "role": "MANAGER"}'
   ```

The access token lasts 10 minutes. Don't add people directly in MongoDB: phone numbers are stored encrypted, and the other services would never hear about them.

## Connect Microsoft 365

Leave comes from "Out of office" entries in Outlook and time off in Teams Shifts. Either one is enough. **This has only been tested against a stand-in for Microsoft, so try it with a test company first.**

**Once, by whoever runs the backend.** In the [Microsoft Entra admin center](https://entra.microsoft.com), register an app:

1. Choose accounts "in any organizational directory", or only yours if one company will use it. In that case also set `MICROSOFT_TENANT`.
2. Add the address in `MICROSOFT_REDIRECT_URI` as a redirect URI of the type **Web**.
3. Under **API permissions**, add these *application* permissions of Microsoft Graph:

   | Permission | For |
   |---|---|
   | `User.ReadBasic.All` | Finding people by their work email. Always needed |
   | `Calendars.ReadBasic.All` | Leave in Outlook |
   | `Schedule.Read.All`, `Team.ReadBasic.All` | Leave in Teams Shifts |

4. In the **Manifest**, set `groupMembershipClaims` to `"DirectoryRole"`. The backend then sees that the person connecting is an administrator, and refuses the connection if it can't.
5. Under **Certificates & secrets**, make a client secret. **It expires**, so put a reminder in your calendar. When it does, leave stops updating.
6. Put the client ID and the secret in the settings above, and restart `calendar-service`.

**Once per company, by an admin of the app** who is also a Global Administrator or Privileged Role Administrator in Microsoft 365:

1. `POST /v1/integrations/microsoft`, then open `signInUrl` in the browser. The whole connection must be finished within 15 minutes.
2. Approve access, then sign in. The browser opens the app with `code` and `state`, or with `error`.
3. The app sends those to `POST /v1/integrations/microsoft/finish`.
4. Give each person their `workEmail`, with `PATCH /v1/people/{personId}`.

`GET /v1/integrations/microsoft` shows when leave was last read, what went wrong, and who wasn't found.

**Alerts in Teams (optional).** You also need a Teams app, which isn't part of this repository. Its manifest must have the client ID from above as `webApplicationInfo.id` and ask for the permission `TeamsActivity.Send.User`. Install it for each person, and set `MICROSOFT_TEAMS_APP_ID` to its ID in the company's app catalog. People then turn on `teams` in their alert settings.

## Not here yet

- Leave for people without a Microsoft 365 account
- The Teams app that alerts in Teams need
- Traces across services. The services can send them (OpenTelemetry), but nothing collects them yet
