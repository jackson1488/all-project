import argparse
from getpass import getpass

from .supabase import ApiError, account_email, create_account, request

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


def main():
    parser = argparse.ArgumentParser(description="Create Diary accounts in the configured Supabase project")
    parser.add_argument("operation", choices=("admin", "demo"))
    parser.add_argument("--email")
    parser.add_argument("--name", default="Diary Administrator")
    args = parser.parse_args()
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
        ensure_account(account_email("student01"), password, "Айбек Асанов", "student")


if __name__ == "__main__":
    main()
