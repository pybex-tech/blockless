#!/usr/bin/env python3
"""Walks through the app the way people would, against services started by run-local.sh."""
import json, os, random, re, struct, sys, time, urllib.error, urllib.request, uuid, zlib
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

URL = os.environ.get("API_URL", "http://localhost:8080")
LOGS = Path(os.environ.get("LOG_DIR") or Path(__file__).resolve().parent.parent / ".run")


def call(method, path, body=None, token=None, version=None):
    headers = {"Content-Type": "application/json", "Idempotency-Key": str(uuid.uuid4())}
    if token:
        headers["Authorization"] = "Bearer " + token
    if version is not None:
        headers["If-Match"] = str(version)
    data = None if body is None else json.dumps(body).encode()
    try:
        with urllib.request.urlopen(urllib.request.Request(URL + path, data, headers, method=method), timeout=15) as reply:
            text = reply.read()
            return reply.status, json.loads(text) if text else {}
    except urllib.error.HTTPError as error:
        text = error.read()
        return error.code, json.loads(text) if text.startswith(b"{") else {}  # a load balancer answers in plain text


def check(what, reply, status, code=None):
    ok = reply[0] == status and (code is None or reply[1].get("code") == code)
    print(("ok    " if ok else "FAIL  ") + what)
    if not ok:
        sys.exit(f"      expected {status} {code or ''}, got {reply}")
    return reply[1]


def wait_for(what, attempt, seconds=30):
    """Kafka carries changes between services, so some take a moment to arrive."""
    start = time.time()
    while time.time() - start < seconds:
        if attempt():
            print(f"ok    {what} (after {time.time() - start:.1f}s)")
            return
        time.sleep(0.1)
    sys.exit(f"FAIL  {what}: gave up after {seconds}s")


def sign_in(phone):
    reply = call("POST", "/v1/auth/otp", {"phone": phone})
    if reply[0] == 429:
        time.sleep(31)
        reply = call("POST", "/v1/auth/otp", {"phone": phone})
    challenge = check(f"ask for a code for {phone}", reply, 202)["challengeId"]
    time.sleep(0.5)
    code = re.findall(re.escape(phone) + r": {code=(\d{6})}", (LOGS / "identity-service.log").read_text())[-1]
    return check("  sign in with it", call("POST", "/v1/auth/token", {"challengeId": challenge, "code": code, "deviceName": "smoke test"}), 200)


def tiny_png():
    def part(name, data):
        return struct.pack(">I", len(data)) + name + data + struct.pack(">I", zlib.crc32(name + data))
    return (b"\x89PNG\r\n\x1a\n" + part(b"IHDR", struct.pack(">IIBBBBB", 1, 1, 8, 2, 0, 0, 0))
            + part(b"tEXt", b"Comment\0hidden note") + part(b"IDAT", zlib.compress(b"\0\xff\0\0")) + part(b"IEND", b""))


def upload(content, content_type, token):
    """Uploads the way the app does: ask for a link, send the file to storage, then have it checked."""
    link = check("ask for an upload link", call("POST", "/v1/files", {"projectId": project, "name": "rack-e.png", "contentType": content_type, "sizeBytes": len(content)}, token), 201)
    with urllib.request.urlopen(urllib.request.Request(link["uploadUrl"], content, link["uploadHeaders"], method="PUT"), timeout=15) as reply:
        assert reply.status == 200
    return check("  upload the photo and have it checked", call("POST", f"/v1/files/{link['id']}/complete", token=token), 200)


def alerts(token):
    return [f"{(a['actor'] or {}).get('name', '')} {a['title']}".strip() for a in call("GET", "/v1/notifications", token=token)[1]["items"]]


def new_phone():
    return f"+91555{random.randrange(10**7):07d}"


admin = sign_in("+915550100001")["accessToken"]
meera_phone, rohan_phone, neha_phone = new_phone(), new_phone(), new_phone()
check("admin adds a manager", call("POST", "/v1/people", {"name": "Meera Joshi", "phone": meera_phone, "role": "MANAGER"}, admin), 201)
signed_in = sign_in(meera_phone)
meera, meera_id = signed_in["accessToken"], signed_in["person"]["id"]

project = check("manager creates a project", call("POST", "/v1/projects", {"name": "Warehouse move", "managerId": meera_id}, meera), 201)["id"]
check("manager cannot add another manager", call("POST", "/v1/people", {"name": "X", "phone": new_phone(), "role": "MANAGER", "managerId": meera_id}, meera), 403, "CANNOT_ADD_PERSON")


def add_employee(name, phone):
    def attempt():
        status, reply = call("POST", "/v1/people", {"name": name, "phone": phone, "role": "EMPLOYEE", "managerId": meera_id, "projectIds": [project]}, meera)
        if status not in (201, 409):
            sys.exit(f"FAIL  add {name}: {status} {reply}")
        return status == 201
    wait_for(f"manager adds {name} to the project (project reached people-service)", attempt)


add_employee("Rohan Deshmukh", rohan_phone)
add_employee("Neha Kulkarni", neha_phone)
rohan_reply, neha_reply = sign_in(rohan_phone), sign_in(neha_phone)
rohan, neha = rohan_reply["accessToken"], neha_reply["accessToken"]
rohan_id, neha_id = rohan_reply["person"]["id"], neha_reply["person"]["id"]
wait_for("both joined the project (people reached work-service)",
         lambda: {rohan_id, neha_id} <= {m["id"] for m in call("GET", f"/v1/projects/{project}/members", token=meera)[1]["items"]})

check("employee cannot create a project", call("POST", "/v1/projects", {"name": "X", "managerId": rohan_id}, rohan), 403, "CANNOT_CREATE_PROJECT")
task = check("employee gives a task to a colleague", call("POST", "/v1/tasks", {"projectId": project, "name": "Return faulty scanners", "assigneeId": neha_id, "dueDate": str(date.today() + timedelta(days=1))}, rohan), 201)
mine = check("colleague sees it in My tasks", call("GET", "/v1/tasks?assigneeId=me", token=neha), 200)
assert mine["summary"] == {"total": 1, "needUpdateToday": 1}, mine
check("colleague hands it back", call("PUT", f"/v1/tasks/{task['id']}/assignee", {"assigneeId": rohan_id}, neha, task["version"]), 200)
check("an old version is refused", call("PUT", f"/v1/tasks/{task['id']}/assignee", {"assigneeId": neha_id}, neha, task["version"]), 412, "STALE_VERSION")
problem = check("errors have a code", call("GET", "/v1/tasks/missing", token=rohan), 404, "NOT_FOUND")
assert problem.get("traceId"), f"no traceId in {problem}"

# Phase 2: updates, files and alerts
kavya_phone = new_phone()
add_employee("Kavya Nair", kavya_phone)
wait_for("  who gets an invitation by SMS", lambda: f"to {kavya_phone}" in (LOGS / "notification-service.log").read_text())
check("Meera's phone signs up for push", call("PUT", "/v1/notifications/devices/smoke-test", {"token": f"token-{meera_id}", "platform": "ANDROID"}, meera), 204)
wait_for("Neha is alerted about the task Rohan gave her", lambda: "Rohan Deshmukh gave you a task" in alerts(neha))
photo = upload(tiny_png(), "image/png", rohan)
assert photo["status"] == "READY", photo
update = {"taskId": task["id"], "status": "BLOCKED", "note": "Out of label rolls for racks E and F.", "fileIds": [photo["id"]]}
wait_for("updates-service has heard that the task is Rohan's again", lambda: call("POST", "/v1/updates", {**update, "status": "BLOCKED", "note": ""}, rohan)[1].get("code") == "NOTE_REQUIRED")
posted = check("Rohan posts an update with the photo", call("POST", "/v1/updates", update, rohan), 201)
check("  the same photo can't be used twice", call("POST", "/v1/updates", update, rohan), 409, "FILE_NOT_READY")
wait_for("  the task becomes blocked (update reached work-service)", lambda: call("GET", f"/v1/tasks/{task['id']}", token=rohan)[1]["status"] == "BLOCKED")
wait_for("  the manager is alerted", lambda: "Rohan Deshmukh is blocked" in alerts(meera))
wait_for("  and gets a push message", lambda: f"Push to token-{meera_id}: Rohan Deshmukh is blocked" in (LOGS / "notification-service.log").read_text())
link = check("the manager opens the photo", call("GET", f"/v1/files/{photo['id']}/link", token=meera), 200)
with urllib.request.urlopen(link["url"], timeout=15) as reply:
    assert b"IDAT" in (body := reply.read()) and b"hidden note" not in body, "the photo still has hidden details"
feed = check("the manager sees it in the team's feed", call("GET", f"/v1/updates?date={posted['workDate']}", token=meera), 200)
assert [u["id"] for u in feed["items"]] == [posted["id"]], feed
comment = check("the manager comments", call("POST", f"/v1/threads/{task['id']}/comments", {"text": "Ask Farhan for spares."}, meera), 201)
thread = check("  it shows under the update", call("GET", f"/v1/threads/{task['id']}", token=neha), 200)
assert [e["kind"] for e in thread["items"]] == ["UPDATE", "COMMENT"], thread
wait_for("  Rohan is alerted", lambda: "Meera Joshi commented on your task" in alerts(rohan))
wait_for("  and the task shows one comment", lambda: call("GET", f"/v1/tasks/{task['id']}", token=rohan)[1]["commentCount"] == 1)
check("the comment is deleted", call("DELETE", f"/v1/threads/{task['id']}/comments/{comment['id']}", token=meera), 204)
wait_for("  and its alert disappears", lambda: "Meera Joshi commented on your task" not in alerts(rohan))
assert check("the manager reminds the team", call("POST", "/v1/notifications/reminders", {"personIds": [rohan_id, neha_id]}, meera), 202) == {"sent": 2, "skipped": 0}
check("  but Rohan can't", call("POST", "/v1/notifications/reminders", {"personIds": [neha_id]}, rohan), 403, "NOT_YOUR_TEAM")
unread = call("GET", "/v1/notifications", token=neha)[1]["unreadCount"]
check("Neha marks everything read", call("POST", "/v1/notifications/read-all", token=neha), 204)
assert unread > 0 and call("GET", "/v1/notifications", token=neha)[1]["unreadCount"] == 0

# Phase 3: the manager's dashboard
racks = check("Rohan gives Neha a task", call("POST", "/v1/tasks", {"projectId": project, "name": "Label racks A to F", "assigneeId": neha_id, "dueDate": str(date.today())}, rohan), 201)


def team_today():
    return call("GET", "/v1/dashboard/team-today", token=meera)[1]


def waiting_for_neha(day):
    """On a day off nobody is expected to post."""
    return [p["id"] for p in day["notPosted"]] == [neha_id] if day["peopleOff"] == 0 else day["peopleOff"] == 2


wait_for("Team today shows who posted and who didn't", lambda: (day := team_today())["teamSize"] == 3 and day["peoplePosted"] == 1 and waiting_for_neha(day))
wait_for("  and what is blocked", lambda: [(b["task"]["id"], b["person"]["name"], b["note"]) for b in team_today()["blocked"]] == [(task["id"], "Rohan Deshmukh", update["note"])])
person_day = check("the manager opens Rohan's day", call("GET", f"/v1/dashboard/people/{rohan_id}", token=meera), 200)
assert (person_day["total"], person_day["updated"], person_day["tasks"][0]["update"]["id"]) == (1, 1, posted["id"]), person_day
check("  but Rohan can't see the team's day", call("GET", "/v1/dashboard/team-today", token=rohan), 403, "NOT_ALLOWED")
check("Neha posts too", call("POST", "/v1/updates", {"taskId": racks["id"], "status": "COMPLETED"}, neha), 201)
wait_for("  and is no longer waited for", lambda: (day := team_today())["peoplePosted"] == 2 and day["notPosted"] == [])

# Phase 4: location. Work hours are widened for a moment, so this works at any time of day
def sent(token, lat):
    now = datetime.now(timezone.utc).isoformat()
    return call("POST", "/v1/location/pings", {"pings": [{"lat": lat, "lng": 73.8475, "accuracyMetres": 18, "recordedAt": now}]}, token)[1]


def where_is_rohan(token=None):
    return call("GET", f"/v1/location/people/{rohan_id}", token=token or meera)[1]


def set_hours(starts, ends, days):
    now = call("GET", "/v1/organisation", token=admin)[1]
    check(f"  admin sets work hours to {starts}-{ends}", call("PATCH", "/v1/organisation", {"workStartsAt": starts, "workEndsAt": ends, "workingDays": days}, admin, now["version"]), 200)


hours = check("work hours are known", call("GET", "/v1/organisation", token=admin), 200)
try:
    set_hours("00:00", "23:59", ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"])
    assert sent(rohan, 18.5)["accepted"] == 0, "a position was kept without consent"
    check("Rohan allows location", call("POST", "/v1/location/consent", {"choice": "ALLOWED", "textVersion": "smoke test"}, rohan), 200)
    wait_for("  and their phone sends it (work hours reached location-service)", lambda: sent(rohan, 18.5308)["accepted"] == 1)
    team = check("the manager opens the team map", call("GET", "/v1/location/team", token=meera), 200)
    assert (team["sharing"], team["total"]) == (1, 3), team
    assert (where_is_rohan()["lat"], where_is_rohan()["area"]) == (18.5308, "Shivajinagar"), where_is_rohan()
    check("  but a teammate can't look", call("GET", f"/v1/location/people/{rohan_id}", token=neha), 404)
    check("Rohan turns sharing off", call("PUT", "/v1/location/sharing", {"on": False}, rohan), 200)
    assert (where_is_rohan()["state"], where_is_rohan()["lat"]) == ("OFF", None), where_is_rohan()
    assert sent(rohan, 18.6)["accepted"] == 0, "a position was kept while sharing was off"
    check("  and on again", call("PUT", "/v1/location/sharing", {"on": True}, rohan), 200)
    assert sent(rohan, 18.7)["accepted"] == 1 and where_is_rohan()["lat"] == 18.7
    # Phase 5: on a holiday nobody works, so nothing is shared
    today = team_today()["date"]
    before = {h["date"]: h["name"] for h in check("everyone sees the holidays", call("GET", f"/v1/holidays?year={today[:4]}", token=rohan), 200)["items"]}
    try:
        check("admin makes today a holiday", call("PUT", f"/v1/holidays/{today}", {"name": "Smoke test"}, admin), 200)
        wait_for("  and sharing stops (it reached location-service)", lambda: sent(rohan, 18.8)["accepted"] == 0 and where_is_rohan()["state"] == "OUTSIDE_WORK_HOURS")
        wait_for("  and Kavya counts as off", lambda: team_today()["peopleOff"] == 1)
        check("  but Rohan can't change holidays", call("DELETE", f"/v1/holidays/{today}", token=rohan), 403, "NOT_ALLOWED")
    finally:
        if today in before:
            check("  admin puts the real holiday back", call("PUT", f"/v1/holidays/{today}", {"name": before[today]}, admin), 200)
        else:
            check("  admin removes it again", call("DELETE", f"/v1/holidays/{today}", token=admin), 204)
    if today not in before:
        wait_for("  and sharing works again", lambda: sent(rohan, 18.9)["accepted"] == 1)
    microsoft = check("admin looks at the Microsoft 365 connection", call("GET", "/v1/integrations/microsoft", token=admin), 200)
    assert not microsoft["connected"], microsoft
    if not microsoft["available"]:
        check("  which needs an app registration first", call("POST", "/v1/integrations/microsoft", token=admin), 409, "MICROSOFT_NOT_SET_UP")
    check("Rohan deletes their history", call("DELETE", "/v1/location/me/history", token=rohan), 204)
finally:
    set_hours(hours["workStartsAt"], hours["workEndsAt"], hours["workingDays"])

check("internal paths are hidden", call("GET", f"/internal/people/{rohan_id}/contact", token=admin), 404)
check("colleague signs out", call("POST", "/v1/auth/logout", token=neha), 204)
check("  and their token stops working at once", call("GET", "/v1/tasks", token=neha), 401)
check("admin deactivates the employee", call("POST", f"/v1/people/{rohan_id}/deactivate", token=admin), 204)
wait_for("  and their token stops working (deactivation reached identity-service)", lambda: call("GET", "/v1/tasks", token=rohan)[0] == 401)
wait_for("  and they leave the team's dashboard", lambda: team_today()["teamSize"] == 2)
print("\nEverything works.")
