# Try the API with curl

Start everything first, as described in the [README](../README.md). Then paste these blocks into one terminal, in order, in the folder `daily-updates-backend`. You need `jq`, which recent versions of macOS include.

To click instead of type, open **Swagger** at <http://localhost:8080/swagger-ui.html>:

1. Run `scripts/sign-in.sh` and copy the token it prints. It works for 10 minutes.
2. Press **Authorize**, paste it, and confirm.
3. Choose a service at the top right, open a call, and press **Try it out**.

## Prepare

`api` runs curl, then shows the status code and the answer. Give it a method, a path, a token, and optionally JSON and more curl options. `get` picks one value out of the last answer.

```bash
API=http://localhost:8080
api() {
  local method=$1 url=$API$2 token=$3 body=$4 out
  local json=()
  if [ $# -gt 3 ]; then shift 4; else shift 3; fi
  [ -z "$body" ] || json=(-H "Content-Type: application/json" -d "$body")
  out=$(curl -sS -X "$method" "$url" -H "Authorization: Bearer $token" -H "Idempotency-Key: $(uuidgen)" "${json[@]}" "$@" -w '\n%{http_code}')
  REPLY_JSON=$(printf '%s\n' "$out" | sed '$d')
  echo "$method ${url#$API} -> $(printf '%s\n' "$out" | tail -1)"
  [ -z "$REPLY_JSON" ] || printf '%s\n' "$REPLY_JSON" | jq .
}
get() { printf '%s' "$REPLY_JSON" | jq -r "$1"; }
new_phone() { echo "+91555$(jot -r 1 1000000 9999999)"; }
TODAY=$(TZ=Asia/Kolkata date +%F)
```

## Sign in

The first admin exists already. No SMS is sent locally: the code is in the log.

```bash
curl -sS -X POST $API/v1/auth/otp -H 'Content-Type: application/json' -d '{"phone": "+915550100001"}'; echo
sleep 1; grep 'code=' .run/identity-service.log | tail -1
```

Exchange it yourself with `POST /v1/auth/token` (`challengeId`, `code`, `deviceName`), or let this do it all. The same number can only ask for a code every 30 seconds.

```bash
sleep 30; ADMIN=$(scripts/sign-in.sh)
api GET /v1/people/me "$ADMIN"
```

## People

The admin adds a manager, who adds two employees.

```bash
MEERA_PHONE=$(new_phone) ROHAN_PHONE=$(new_phone) NEHA_PHONE=$(new_phone)
api POST /v1/people "$ADMIN" "{\"name\": \"Meera Joshi\", \"phone\": \"$MEERA_PHONE\", \"role\": \"MANAGER\"}"
MEERA_ID=$(get .id)
MEERA=$(scripts/sign-in.sh $MEERA_PHONE)
api POST /v1/people "$MEERA" "{\"name\": \"Rohan Deshmukh\", \"phone\": \"$ROHAN_PHONE\", \"role\": \"EMPLOYEE\", \"managerId\": \"$MEERA_ID\"}"
ROHAN_ID=$(get .id)
api POST /v1/people "$MEERA" "{\"name\": \"Neha Kulkarni\", \"phone\": \"$NEHA_PHONE\", \"role\": \"EMPLOYEE\", \"managerId\": \"$MEERA_ID\"}"
NEHA_ID=$(get .id)
ROHAN=$(scripts/sign-in.sh $ROHAN_PHONE)
NEHA=$(scripts/sign-in.sh $NEHA_PHONE)
api GET /v1/people "$MEERA"
```

## Projects and tasks

The pauses give Kafka a moment to carry changes from one service to the next.

```bash
sleep 2
api POST /v1/projects "$MEERA" "{\"name\": \"Warehouse move\", \"managerId\": \"$MEERA_ID\", \"memberIds\": [\"$ROHAN_ID\", \"$NEHA_ID\"]}"
PROJECT=$(get .id)
api GET /v1/projects/$PROJECT/members "$ROHAN"
api POST /v1/tasks "$ROHAN" "{\"projectId\": \"$PROJECT\", \"name\": \"Return faulty scanners\", \"assigneeId\": \"$NEHA_ID\", \"dueDate\": \"$TODAY\"}"
TASK=$(get .id) VERSION=$(get .version)
api PUT /v1/tasks/$TASK/assignee "$NEHA" "{\"assigneeId\": \"$ROHAN_ID\"}" -H "If-Match: $VERSION"
VERSION=$(get .version)
api PATCH /v1/tasks/$TASK "$MEERA" '{"details": "Two scanners from dock 3."}' -H "If-Match: $VERSION"
api GET '/v1/tasks?assigneeId=me' "$ROHAN"
```

## Files, updates and comments

The app uploads files straight to storage, with a link from the API. This makes a tiny picture and sends it.

```bash
sleep 2
echo iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4z8AAAAMBAQDJ/pLvAAAAAElFTkSuQmCC | base64 -d > /tmp/rack.png
api POST /v1/files "$ROHAN" "{\"projectId\": \"$PROJECT\", \"name\": \"rack.png\", \"contentType\": \"image/png\", \"sizeBytes\": $(wc -c < /tmp/rack.png | tr -d ' ')}"
FILE=$(get .id)
curl -sS -X PUT "$(get .uploadUrl)" -H 'Content-Type: image/png' --data-binary @/tmp/rack.png -w 'upload -> %{http_code}\n'
api POST /v1/files/$FILE/complete "$ROHAN"
api POST /v1/updates "$ROHAN" "{\"taskId\": \"$TASK\", \"status\": \"BLOCKED\", \"note\": \"Out of label rolls.\", \"fileIds\": [\"$FILE\"]}"
api POST /v1/threads/$TASK/comments "$MEERA" '{"text": "Ask Farhan for spares."}'
api GET /v1/threads/$TASK "$NEHA"
api GET "/v1/updates?date=$TODAY" "$MEERA"
api GET /v1/files/$FILE/link "$MEERA"
```

## Alerts and reminders

```bash
sleep 2
api GET /v1/notifications "$MEERA"
api POST /v1/notifications/reminders "$MEERA" "{\"personIds\": [\"$NEHA_ID\"]}"
api GET /v1/notifications "$NEHA"
api POST /v1/notifications/read-all "$NEHA"
api PUT /v1/notifications/preferences "$NEHA" '{"tasks": true, "updates": false, "comments": true, "reminders": true}'
```

## Dashboard

```bash
api GET /v1/dashboard/team-today "$MEERA"
api GET /v1/dashboard/people/$ROHAN_ID "$MEERA"
```

## Location

Positions are only kept during work hours, so this first makes every hour a work hour.

```bash
api GET /v1/organisation "$ADMIN"
HOURS=$(get '{workStartsAt, workEndsAt, workingDays}')
api PATCH /v1/organisation "$ADMIN" '{"workStartsAt": "00:00", "workEndsAt": "23:59", "workingDays": ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"]}' -H "If-Match: $(get .version)"
api POST /v1/location/consent "$ROHAN" '{"choice": "ALLOWED", "textVersion": "2026-12"}'
sleep 2
position() { echo "{\"pings\": [{\"lat\": 18.5308, \"lng\": 73.8475, \"accuracyMetres\": 18, \"recordedAt\": \"$(date -u +%FT%TZ)\"}]}"; }
api POST /v1/location/pings "$ROHAN" "$(position)"
api GET /v1/location/team "$MEERA"
```

## Holidays

On a holiday nobody works, so positions are discarded.

```bash
api PUT /v1/holidays/$TODAY "$ADMIN" '{"name": "Test holiday"}'
sleep 2
api POST /v1/location/pings "$ROHAN" "$(position)"
api GET "/v1/holidays?year=${TODAY%%-*}" "$ROHAN"
api DELETE /v1/holidays/$TODAY "$ADMIN"
api GET /v1/integrations/microsoft "$ADMIN"
```

Turn sharing off, and put the work hours back:

```bash
api PUT /v1/location/sharing "$ROHAN" '{"on": false}'
api GET /v1/organisation "$ADMIN" > /dev/null
api PATCH /v1/organisation "$ADMIN" "$HOURS" -H "If-Match: $(get .version)"
```

## Things that must fail

| Call | Expect |
|---|---|
| Any call without a valid token | 401 `SIGN_IN_REQUIRED` |
| An employee creates a project | 403 `CANNOT_CREATE_PROJECT` |
| A task that doesn't exist | 404 `NOT_FOUND` |
| Changing a task with an old version | 412 `STALE_VERSION` |
| Adding a person without a name | 400 `INVALID_INPUT` |
| An employee opens the team dashboard | 403 `NOT_ALLOWED` |
| An internal path, even as admin | 404 `NOT_FOUND` |

```bash
api GET /v1/people/me not-a-token
api POST /v1/projects "$ROHAN" "{\"name\": \"X\", \"managerId\": \"$ROHAN_ID\"}"
api GET /v1/tasks/missing "$ROHAN"
api PATCH /v1/tasks/$TASK "$MEERA" '{"name": "X"}' -H 'If-Match: 1'
api POST /v1/people "$ADMIN" '{"name": "", "phone": "12"}'
api GET /v1/dashboard/team-today "$ROHAN"
api GET /internal/people/$ROHAN_ID/contact "$ADMIN"
```

## Sign out

The second call answers 401, because the token stops working at once.

```bash
api POST /v1/auth/logout "$NEHA"
api GET /v1/people/me "$NEHA"
```
