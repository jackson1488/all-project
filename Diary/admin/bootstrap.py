import argparse
from getpass import getpass

from .provision_students import known_users, name_login
from .supabase import ApiError, account_email, create_account, request

DEMO_STUDENT_NAME = "Айбек Асанов"
DEMO_STUDENT_LOGIN = name_login(DEMO_STUDENT_NAME)

TEACHERS = (
    "Айгүл Асанова", "Канат Темиров", "Айнура Бекова", "Азамат Токтогулов",
    "Мээрим Садыкова", "Нурлан Ибраимов", "Жылдыз Осмонова", "Эрлан Маматов",
    "Элмира Төлөнова", "Бакыт Болотбеков", "Айдай Муратова", "Адилет Жумаев",
    "Нургүл Исакова", "Мирлан Касымов",
)


def ensure_account(email, password, name, role):
    try:
        create_account(email, password, name, role)
    except ApiError as error:
        if error.status not in (409, 422):
            raise
        page = 1
        while True:
            users = request("/auth/v1/admin/users", privileged=True,
                            params={"page": page, "per_page": 200})["users"]
            match = next((user for user in users if user.get("email") == email), None)
            if match:
                profiles = request("/rest/v1/profiles", privileged=True,
                                   params={"id": f"eq.{match['id']}", "select": "role"})
                if not profiles or profiles[0]["role"] != role:
                    raise RuntimeError(f"Existing account {email} has no matching Diary role") from error
                break
            if len(users) < 200:
                raise
            page += 1
    print(f"{role}: {email if role == 'admin' else email.split('@', 1)[0]}")


def configure_shared_demo():
    targets = (("teacher01", "teacher"), (DEMO_STUDENT_LOGIN, "student"))
    by_email = known_users(lambda path, **kwargs: request(path, privileged=True, **kwargs))
    for login, role in targets:
        email = account_email(login)
        user_id = by_email.get(email)
        profiles = request("/rest/v1/profiles", privileged=True,
                           params={"id": f"eq.{user_id}", "select": "role,active"}) if user_id else []
        if profiles != [{"role": role, "active": True}]:
            raise RuntimeError(f"Active {role} demo account {login} is required")
    user_id = by_email[account_email("teacher01")]
    request(f"/auth/v1/admin/users/{user_id}", method="PUT", privileged=True,
            data={"password": "DiaryDemo-demo"})
    print(f"Shared demo teacher configured. Shared demo student: {DEMO_STUDENT_LOGIN}")


def main():
    parser = argparse.ArgumentParser(description="Create Diary accounts in the configured Supabase project")
    parser.add_argument("operation", choices=("admin", "demo", "shared-demo"))
    parser.add_argument("--email")
    parser.add_argument("--name", default="Diary Administrator")
    args = parser.parse_args()
    if args.operation == "shared-demo":
        configure_shared_demo()
        return
    if args.operation == "admin" and not args.email:
        parser.error("--email is required for admin")
    password = getpass("Password (at least 12 characters): ")
    if len(password) < 12:
        parser.error("Password must be at least 12 characters")
    if args.operation == "admin":
        ensure_account(args.email, password, args.name, "admin")
    else:
        for number, name in enumerate(TEACHERS, 1):
            ensure_account(account_email(f"teacher{number:02}"), password, name, "teacher")
        ensure_account(account_email(DEMO_STUDENT_LOGIN), DEMO_STUDENT_LOGIN, DEMO_STUDENT_NAME, "student")


if __name__ == "__main__":
    main()
