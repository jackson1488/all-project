"""Provision name-based logins for the synthetic Diary college."""

import csv
import os
import re
import time
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path

import httpx

from .supabase import ApiError, account_email, create_account, request

ROSTER = Path(__file__).resolve().parents[1] / ".env.student-accounts.csv"
COLUMNS = ("student_number", "name", "login", "password")
TRANSLITERATION = str.maketrans({
    "а": "a", "б": "b", "в": "v", "г": "g", "д": "d", "е": "e", "ё": "yo",
    "ж": "zh", "з": "z", "и": "i", "й": "i", "к": "k", "л": "l", "м": "m",
    "н": "n", "ң": "ng", "о": "o", "ө": "o", "п": "p", "р": "r", "с": "s",
    "т": "t", "у": "u", "ү": "u", "ф": "f", "х": "kh", "ц": "ts", "ч": "ch",
    "ш": "sh", "щ": "shch", "ъ": "", "ы": "y", "ь": "", "э": "e", "ю": "yu",
    "я": "ya",
})
TRANSIENT_ERRORS = (429, 500, 502, 503, 504)


def name_login(name):
    return ".".join(re.findall(r"[a-z0-9]+", name.lower().translate(TRANSLITERATION)))


def known_users(call):
    users = {}
    page = 1
    while True:
        results = call("/auth/v1/admin/users", params={"page": page, "per_page": 200})["users"]
        users.update((user["email"], user["id"]) for user in results if user.get("email"))
        if len(results) < 200:
            return users
        page += 1


def all_rows(call, table, **filters):
    result = []
    while True:
        batch = call(f"/rest/v1/{table}", params={**filters, "limit": 500, "offset": len(result)})
        result.extend(batch)
        if len(batch) < 500:
            return result


def roster_credentials(students):
    records = []
    known = set()
    for student in students:
        number = student["student_number"]
        login = name_login(student["name"])
        if len(login) < 8 or login in known:
            raise ValueError(f"Invalid or duplicate name-based login for {number}")
        account_email(login)
        known.add(login)
        records.append({
            "student_number": number, "name": student["name"], "login": login, "password": login,
        })
    return records


def write_roster(records):
    os.umask(0o077)
    temp = ROSTER.with_name(ROSTER.name + ".tmp")
    with temp.open("w", encoding="utf-8", newline="") as file:
        writer = csv.DictWriter(file, fieldnames=COLUMNS)
        writer.writeheader()
        writer.writerows(records)
    temp.chmod(0o600)
    temp.replace(ROSTER)


def plan_accounts(students, credentials, users, profiles):
    emails = {user_id: email for email, user_id in users.items()}
    plans = []
    for student, record in zip(students, credentials, strict=True):
        email = account_email(record["login"])
        linked_id = student["account_id"]
        target_id = users.get(email)
        if linked_id and target_id and linked_id != target_id:
            raise RuntimeError(f"{email} belongs to another account")
        user_id = linked_id or target_id
        old_email = emails.get(user_id)
        profile = profiles.get(user_id)
        if user_id:
            if not old_email or not profile or profile["role"] != "student" or not profile["active"]:
                raise RuntimeError(f"{record['student_number']} lacks an active student account")
            number = record["student_number"]
            legacy_login = "student01" if number == "DEMO-01-01" else "student-" + number.removeprefix("DEMO-").lower()
            if old_email not in (email, account_email(legacy_login)):
                raise RuntimeError(f"{record['student_number']} is linked to a non-demo account")
        plans.append((student, record, email, user_id, old_email, profile))
    return plans


def provision(call, client, student, record, email, user_id, old_email, profile):
    if user_id is None:
        user_id = create_account(email, record["password"], record["name"], "student", client=client)
    else:
        if old_email != email:
            account = call(f"/auth/v1/admin/users/{user_id}", method="PUT", data={
                "email": email, "password": record["password"], "email_confirm": True,
            })
            if account.get("email") != email:
                raise RuntimeError(f"Supabase did not confirm the new login for {record['student_number']}")
        if profile["name"] != record["name"]:
            call("/rest/v1/profiles", method="PATCH", params={"id": f"eq.{user_id}"}, data={"name": record["name"]})

    if student["account_id"] == user_id:
        return
    linked = call("/rest/v1/students", method="PATCH",
                  params={"id": f"eq.{student['id']}", "account_id": "is.null"},
                  data={"account_id": user_id}, prefer="return=representation")
    if not linked:
        current = call("/rest/v1/students", params={"id": f"eq.{student['id']}"})
        if not current or current[0]["account_id"] != user_id:
            raise RuntimeError(f"{record['student_number']} could not be linked")


def main():
    with httpx.Client(limits=httpx.Limits(max_connections=20, max_keepalive_connections=20)) as client:
        def call(path, **kwargs):
            for attempt in range(4):
                try:
                    return request(path, privileged=True, client=client, **kwargs)
                except ApiError as error:
                    if attempt == 3 or error.status not in TRANSIENT_ERRORS:
                        raise
                    time.sleep(2 ** attempt)

        students = all_rows(call, "students", select="id,name,student_number,account_id",
                            student_number="like.DEMO-*", order="student_number")
        if len(students) != 1000 or students[0]["student_number"] != "DEMO-01-01":
            raise RuntimeError("Expected the 1000 rows from supabase/demo_roster.sql")

        users = known_users(call)
        profiles = {row["id"]: row for row in all_rows(call, "profiles", select="id,name,role,active", order="id")}
        credentials = roster_credentials(students)
        plans = plan_accounts(students, credentials, users, profiles)
        errors = []
        with ThreadPoolExecutor(max_workers=12) as pool:
            jobs = {pool.submit(provision, call, client, *plan): plan[1]["student_number"] for plan in plans}
            for completed, future in enumerate(as_completed(jobs), 1):
                try:
                    future.result()
                except Exception as error:
                    errors.append((jobs[future], str(error)))
                if completed % 100 == 0 or completed == len(jobs):
                    print(f"Processed {completed}/{len(jobs)} accounts; errors: {len(errors)}", flush=True)

        if errors:
            for student_number, error in errors[:10]:
                print(f"{student_number}: {error}", flush=True)
            raise SystemExit(f"{len(errors)} accounts incomplete. Retry to finish the migration.")
        write_roster(credentials)
        print(f"All {len(credentials)} demo students are linked. Credentials: {ROSTER.name}")


if __name__ == "__main__":
    main()
