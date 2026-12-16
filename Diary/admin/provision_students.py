"""Provision private logins for the seeded Diary student roster."""

import csv
import os
import secrets
import time
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path

from .supabase import ApiError, account_email, create_account, request

ROSTER = Path(__file__).resolve().parents[1] / ".env.student-accounts.csv"
COLUMNS = ("student_number", "name", "login", "password")


def known_users():
    users = {}
    page = 1
    while True:
        results = request("/auth/v1/admin/users", privileged=True,
                          params={"page": page, "per_page": 200})["users"]
        for user in results:
            users[user.get("email")] = user["id"]
        if len(results) < 200:
            return users
        page += 1


def roster_credentials(students, users):
    previous = {}
    if ROSTER.exists():
        with ROSTER.open(encoding="utf-8", newline="") as file:
            previous = {record["student_number"]: record for record in csv.DictReader(file)}

    result = []
    for student in students:
        number = student["student_number"]
        if number == "DEMO-01-01":
            continue
        login = "student-" + number.removeprefix("DEMO-").lower()
        old = previous.get(number)
        if account_email(login) in users and (not old or old["login"] != login):
            raise RuntimeError(f"Password for the existing account {login} is unavailable in {ROSTER.name}")
        result.append({
            "student_number": number, "name": student["name"], "login": login,
            "password": old["password"] if old else secrets.token_urlsafe(15),
        })

    os.umask(0o077)
    temp = ROSTER.with_name(ROSTER.name + ".tmp")
    with temp.open("w", encoding="utf-8", newline="") as file:
        writer = csv.DictWriter(file, fieldnames=COLUMNS)
        writer.writeheader()
        writer.writerows(result)
    temp.chmod(0o600)
    temp.replace(ROSTER)
    return result


def provision(student, record, known, profiles):
    email = account_email(record["login"])
    user_id = known.get(email)
    if student["account_id"] and student["account_id"] != user_id:
        raise RuntimeError(f"{record['student_number']} is already linked to a different account")
    if user_id:
        profile = profiles.get(user_id)
        if not profile or profile["role"] != "student" or not profile["active"]:
            raise RuntimeError(f"{record['login']} lacks an active student profile")
        if student["account_id"] == user_id:
            return
    else:
        user_id = create_account(email, record["password"], record["name"], "student")

    for attempt in range(4):
        try:
            linked = request("/rest/v1/students", method="PATCH", privileged=True,
                             params={"id": f"eq.{student['id']}", "account_id": "is.null"},
                             data={"account_id": user_id}, prefer="return=representation")
            if not linked:
                current = request("/rest/v1/students", privileged=True, params={"id": f"eq.{student['id']}"})
                if not current or current[0]["account_id"] != user_id:
                    raise RuntimeError(f"{record['student_number']} could not be linked")
            return
        except ApiError as error:
            if attempt == 3 or error.status not in (429, 500, 502, 503, 504):
                raise
            time.sleep(2 ** attempt)


def main():
    students = request("/rest/v1/students", privileged=True, params={
        "select": "id,name,student_number,account_id", "student_number": "like.DEMO-*",
        "order": "student_number", "limit": 1000,
    })
    if len(students) != 600 or not students[0]["account_id"] or students[0]["student_number"] != "DEMO-01-01":
        raise RuntimeError("Expected the 600 seeded students and the linked student01 account")

    known = known_users()
    profiles = {row["id"]: row for row in request("/rest/v1/profiles", privileged=True,
                params={"select": "id,role,active", "limit": 1000})}
    credentials = roster_credentials(students, known)
    by_number = {student["student_number"]: student for student in students}
    errors = []
    with ThreadPoolExecutor(max_workers=10) as pool:
        jobs = {pool.submit(provision, by_number[record["student_number"]], record, known, profiles):
                record["student_number"] for record in credentials}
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
        raise SystemExit(f"{len(errors)} accounts incomplete. Retrying reuses {ROSTER.name}.")
    print(f"The demo student and {len(credentials)} individual students are linked. Credentials: {ROSTER.name}")


if __name__ == "__main__":
    main()
