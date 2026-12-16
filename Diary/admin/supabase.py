import os
import re
from pathlib import Path

import httpx
from dotenv import load_dotenv

load_dotenv(Path(__file__).resolve().parents[1] / ".env")


class ApiError(Exception):
    def __init__(self, status: int, message: str):
        super().__init__(message)
        self.status = status


def request(path: str, *, method="GET", token=None, privileged=False, params=None, data=None, prefer=None,
            client=None):
    url = os.getenv("SUPABASE_URL", "").rstrip("/")
    key_name = "SUPABASE_SECRET_KEY" if privileged else "SUPABASE_PUBLISHABLE_KEY"
    key = os.getenv(key_name, "")
    if not url or not key:
        raise ApiError(503, f"Configure SUPABASE_URL and {key_name} in .env")
    headers = {"apikey": key}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    if prefer:
        headers["Prefer"] = prefer
    try:
        transport = client.request if client is not None else httpx.request
        response = transport(method, url + path, headers=headers, params=params, json=data, timeout=18)
    except httpx.RequestError as exc:
        raise ApiError(503, "Supabase is unavailable") from exc
    if response.is_error:
        try:
            details = response.json()
            message = details.get("message") or details.get("msg") or details.get("error_description")
        except (ValueError, AttributeError):
            message = None
        raise ApiError(response.status_code, message or "Supabase request failed")
    return response.json() if response.content else None


def account_email(login: str) -> str:
    username = login.strip().lower()
    if not 2 <= len(username) <= 64 or not re.fullmatch(r"[a-z0-9][a-z0-9_-]*(?:[.][a-z0-9][a-z0-9_-]*)*", username):
        raise ValueError("Use 2–64 characters with Latin letters, numbers, dots, hyphens or underscores")
    return f"{username}@diary.example"


def create_account(email: str, password: str, name: str, role: str, *, client=None) -> str:
    user = request("/auth/v1/admin/users", method="POST", privileged=True, data={
        "email": email, "password": password, "email_confirm": True,
    }, client=client)
    user_id = user["id"]
    try:
        request("/rest/v1/profiles", method="POST", privileged=True, data={
            "id": user_id, "name": name, "role": role,
        }, client=client)
    except ApiError:
        request(f"/auth/v1/admin/users/{user_id}", method="DELETE", privileged=True, client=client)
        raise
    return user_id
