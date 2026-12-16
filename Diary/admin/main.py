import secrets
import time
from dataclasses import dataclass
from pathlib import Path
from datetime import datetime
from zoneinfo import ZoneInfo
from uuid import UUID

from fastapi import FastAPI, Form, HTTPException, Request
from fastapi.responses import RedirectResponse
from fastapi.staticfiles import StaticFiles
from fastapi.templating import Jinja2Templates

from .supabase import ApiError, account_email, create_account, request as api

BASE = Path(__file__).parent
app = FastAPI(title="Diary", docs_url=None, redoc_url=None, openapi_url=None)
app.mount("/static", StaticFiles(directory=BASE / "static"), name="static")
templates = Jinja2Templates(directory=BASE / "templates")
COLLEGE_ZONE = ZoneInfo("Asia/Bishkek")
LABELS = {
    "ru": "Вход|Почта|Пароль|Войти|Выйти|Аккаунты|Группы|Студенты|Предметы|Назначения|Расписание|Журнал|Чаты|История|Сохранить|Добавить|Выбрать|Отправить|Присутствовал|Отсутствовал|Не отмечено|Имя|Роль|Активен|Действия|Студент|Преподаватель|Администратор|Переписку может просматривать администратор.|Кабинет|Начало|Окончание|Удалить|Удалить запись и связанные данные?|Логин|Код группы",
    "ky": "Кирүү|Почта|Сырсөз|Кирүү|Чыгуу|Аккаунттар|Топтор|Студенттер|Сабактар|Дайындоолор|Жүгүртмө|Журнал|Каттар|Тарых|Сактоо|Кошуу|Тандоо|Жөнөтүү|Катышты|Катышкан жок|Белгиленген жок|Аты|Ролу|Активдүү|Аракеттер|Студент|Окутуучу|Администратор|Каттарды администратор көрө алат.|Кабинет|Башталышы|Аякташы|Өчүрүү|Жазуу жана байланышкан маалыматтар өчүрүлсүнбү?|Логин|Топ коду",
    "en": "Sign in|Email|Password|Sign in|Sign out|Accounts|Groups|Students|Subjects|Assignments|Timetable|Gradebook|Chats|History|Save|Add|Choose|Send|Present|Absent|Unmarked|Name|Role|Active|Actions|Student|Teacher|Administrator|The administrator can read conversations.|Room|Starts|Ends|Delete|Delete this record and related data?|Username|Group code",
}
KEYS = "login email password sign_in sign_out accounts groups students subjects assignments lessons marks chats audit save add choose send present absent unmarked name role active actions student teacher admin notice room starts ends delete confirm_delete username group_code".split()
NAV = ("accounts", "groups", "students", "subjects", "assignments", "lessons", "marks", "chats", "audit")


@dataclass
class Session:
    token: str
    refresh: str
    user_id: str
    expires: float
    csrf: str
    last_used: float

    def call(self, path, **kwargs):
        return api(path, token=self.token, **kwargs)


sessions: dict[str, Session] = {}
cookie = "diary_session"


def render(req, page, *, status=200, **context):
    locale = req.cookies.get("diary_locale", "ru")
    return templates.TemplateResponse(request=req, name="index.html", status_code=status, context={
        "page": page, "nav": NAV, "locale": locale, "t": dict(zip(KEYS, LABELS.get(locale, LABELS["ru"]).split("|"))), **context,
    })


def authenticate(req: Request) -> Session | None:
    identifier = req.cookies.get(cookie, "")
    session = sessions.get(identifier)
    now = time.time()
    if not session or now - session.last_used > 8 * 3600:
        sessions.pop(identifier, None)
        return None
    try:
        if session.expires < now + 30:
            state = api("/auth/v1/token", method="POST", params={"grant_type": "refresh_token"},
                        data={"refresh_token": session.refresh})
            session.token, session.refresh = state["access_token"], state["refresh_token"]
            session.expires = now + state["expires_in"]
        people = session.call("/rest/v1/profiles", params={
            "id": f"eq.{session.user_id}", "select": "role,active",
        })
        if people and people[0]["role"] == "admin" and people[0]["active"]:
            session.last_used = now
            return session
    except ApiError as error:
        if error.status not in (400, 401, 403):
            raise
    sessions.pop(identifier, None)
    return None


def rows(session, table, *, limit=200, **params):
    return session.call(f"/rest/v1/{table}", params={"limit": limit, **params})


def ident(value):
    return str(UUID(value))


def field(form, key, limit=120):
    value = str(form.get(key, "")).strip()
    if not value or len(value) > limit:
        raise ValueError(f"Invalid field: {key}")
    return value


@app.middleware("http")
async def local_browser(req: Request, next_handler):
    if req.url.hostname not in ("localhost", "127.0.0.1", "testserver"):
        return RedirectResponse("http://127.0.0.1:8000/", status_code=303)
    if req.method == "POST":
        origin = req.headers.get("origin")
        if origin != f"{req.url.scheme}://{req.url.netloc}":
            return render(req, "login", status=403, error="Request origin is invalid")
    response = await next_handler(req)
    response.headers["X-Content-Type-Options"] = "nosniff"
    response.headers["Content-Security-Policy"] = "default-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'"
    response.headers["Cache-Control"] = "no-store"
    return response


@app.get("/")
def index(req: Request):
    return RedirectResponse("/accounts", status_code=303)


@app.get("/locale/{locale}")
def language(locale: str):
    response = RedirectResponse("/", status_code=303)
    if locale in LABELS:
        response.set_cookie("diary_locale", locale, samesite="strict", max_age=31536000)
    return response


@app.post("/login")
def login(req: Request, email: str = Form(), password: str = Form()):
    username = email.strip()
    if username.lower() == "admin":
        username = "admin@diary.example"
    try:
        state = api("/auth/v1/token", method="POST", params={"grant_type": "password"},
                    data={"email": username, "password": password})
        now = time.time()
        session = Session(state["access_token"], state["refresh_token"], state["user"]["id"],
                          now + state["expires_in"], secrets.token_urlsafe(32), now)
        people = rows(session, "profiles", id=f"eq.{session.user_id}", select="role,active")
        if not people or people[0]["role"] != "admin" or not people[0]["active"]:
            raise ApiError(403, "Administrator access required")
    except ApiError as error:
        return render(req, "login", error=str(error), status=403 if error.status < 500 else 503)
    for key, value in list(sessions.items()):
        if now - value.last_used > 8 * 3600:
            sessions.pop(key, None)
    identifier = secrets.token_urlsafe(32)
    sessions[identifier] = session
    response = RedirectResponse("/accounts", status_code=303)
    response.set_cookie(cookie, identifier, httponly=True, samesite="strict", max_age=28800)
    return response


@app.get("/{page}")
def show(req: Request, page: str, item: str = "", offset: int = 0):
    if page not in NAV:
        raise HTTPException(404)
    try:
        session = authenticate(req)
        if not session:
            return render(req, "login")
        context = {"session": session, "item": ident(item) if item else "", "offset": max(offset, 0)}
        if page == "accounts":
            context["records"] = rows(session, "profiles", order="name", offset=context["offset"])
        elif page == "groups":
            context["records"] = rows(session, "groups", order="code")
        elif page == "students":
            context["groups"] = rows(session, "groups", order="code")
            context["accounts"] = rows(session, "profiles", limit=1000, role="eq.student", order="name")
            context["records"] = rows(session, "students", order="name", offset=context["offset"],
                                      **({"group_id": f"eq.{item}"} if item else {}))
        elif page == "subjects":
            context["records"] = rows(session, "subjects", order="code")
        elif page in ("assignments", "lessons", "marks"):
            if page == "assignments":
                context["groups"] = rows(session, "groups", order="code")
                context["subjects"] = rows(session, "subjects", order="code")
                context["teachers"] = rows(session, "profiles", role="eq.teacher", active="eq.true", order="name")
                context["records"] = rows(session, "assignments", select="*,groups(code,title),subjects(code),profiles(name)",
                                          offset=context["offset"], order="group_id,subject_id")
            else:
                context["assignments"] = rows(session, "assignments", limit=1000, select="*,groups(code,title),subjects(code),profiles(name)")
                context["lessons"] = rows(session, "lessons", select="*,groups(code,title),assignments(subjects(code))",
                                          order="starts_at.desc", offset=context["offset"])
                for lesson in context["lessons"]:
                    format_time = lambda value: datetime.fromisoformat(value).astimezone(COLLEGE_ZONE)
                    lesson["local_start"] = format_time(lesson["starts_at"]).strftime("%Y-%m-%dT%H:%M")
                    lesson["local_end"] = format_time(lesson["ends_at"]).strftime("%Y-%m-%dT%H:%M")
                if item and page == "marks":
                    lesson = rows(session, "lessons", id=f"eq.{item}")[0]
                    context["group_id"] = lesson["group_id"]
                    context["records"] = rows(session, "students", group_id=f"eq.{lesson['group_id']}", order="name")
                    context["values"] = {mark["student_id"]: mark for mark in rows(session, "marks", lesson_id=f"eq.{item}")}
        elif page == "chats":
            context["contacts"] = session.call("/rest/v1/rpc/chat_contacts", method="POST", data={})
            context["records"] = rows(session, "conversations", select="*,teacher:profiles!teacher_id(name),other:profiles!other_id(name)",
                                      offset=context["offset"], order="id")
            if item:
                conversation = rows(session, "conversations", id=f"eq.{item}")[0]
                context["can_send"] = session.user_id in (conversation["teacher_id"], conversation["other_id"])
                context["messages"] = list(reversed(rows(session, "messages", conversation_id=f"eq.{item}",
                    select="*,profiles(name)", order="sent_at.desc,id.desc", limit=100)))
        else:
            context["records"] = rows(session, "mark_audit", select="*,profiles(name)", order="changed_at.desc", offset=context["offset"])
        return render(req, page, **context)
    except (ValueError, IndexError):
        raise HTTPException(404)
    except ApiError as error:
        return render(req, page, session=locals().get("session"), error=str(error), status=503)


@app.post("/{page}")
async def save(req: Request, page: str):
    from starlette.concurrency import run_in_threadpool
    form = await req.form()
    return await run_in_threadpool(change, req, page, form)


def change(req, page, form):
    session = authenticate(req)
    if not session or not secrets.compare_digest(str(form.get("csrf", "")), session.csrf):
        raise HTTPException(403)
    if page == "logout":
        sessions.pop(req.cookies.get(cookie, ""), None)
        response = RedirectResponse("/", status_code=303)
        response.delete_cookie(cookie)
        return response
    action = form.get("action")
    target = ""
    try:
        item = ident(form["id"]) if form.get("id") else None
        if page == "accounts":
            if item and action == "reset_password":
                people = rows(session, "profiles", id=f"eq.{item}", select="id,name,role,active,must_change_password")
                if not people or people[0]["role"] not in ("student", "teacher") or not people[0]["active"]:
                    raise ValueError("Select an active student or teacher")
                password = str(form.get("temporary_password", "")) or secrets.token_urlsafe(18)
                if not 12 <= len(password) <= 64 or len(password.encode()) > 72:
                    raise ValueError("Use 12–64 characters and at most 72 bytes for the temporary password")
                account = api(f"/auth/v1/admin/users/{item}", method="PUT", privileged=True, data={
                    "password": password,
                    "app_metadata": {"diary_password_reset": secrets.token_hex(16)},
                })
                response = render(req, "accounts", session=session, records=[],
                                  temporary_password=password, reset_name=people[0]["name"],
                                  reset_login=account["email"].removesuffix("@diary.example"), offset=0)
                response.headers["Cache-Control"] = "no-store"
                return response
            if item:
                if item == session.user_id:
                    raise ValueError("Manage the initial administrator through the Supabase dashboard")
                api("/rest/v1/profiles", method="PATCH", privileged=True, params={"id": f"eq.{item}", "role": "neq.admin"},
                    data={"name": field(form, "name"), "active": form.get("active") == "on"})
            else:
                role = field(form, "role")
                if role not in ("student", "teacher"):
                    raise ValueError("Invalid account role")
                password = str(form.get("password", ""))
                if not 12 <= len(password) <= 128:
                    raise ValueError("Use 12–128 characters for the password")
                create_account(account_email(field(form, "username", 64)), password, field(form, "name"), role)
        elif page == "chats":
            if action == "open":
                target = session.call("/rest/v1/rpc/open_chat", method="POST", data={"contact_id": ident(form["contact"])})
            elif item and action == "send":
                session.call("/rest/v1/messages", method="POST",
                             data={"conversation_id": item, "sender_id": session.user_id, "body": field(form, "body", 4000)})
                target = item
            else:
                raise ValueError("Invalid message action")
        elif page == "marks":
            attendance = form.get("attendance") or None
            grade = int(form["grade"]) if form.get("grade") else None
            if grade not in (None, 2, 3, 4, 5) or attendance not in (None, "present", "absent"):
                raise ValueError("Invalid mark")
            target = ident(form["lesson_id"])
            session.call("/rest/v1/marks", method="POST", params={"on_conflict": "lesson_id,student_id"},
                         prefer="resolution=merge-duplicates", data={
                             "lesson_id": target, "student_id": ident(form["student_id"]),
                             "group_id": ident(form["group_id"]), "grade": grade, "attendance": attendance,
                         })
        elif page in ("groups", "students", "subjects", "assignments", "lessons"):
            if action == "delete" and item:
                session.call(f"/rest/v1/{page}", method="DELETE", params={"id": f"eq.{item}"})
            else:
                if page == "groups":
                    data = {"code": field(form, "code", 40)}
                    if "title" in form:
                        title = str(form["title"]).strip()
                        if len(title) > 80:
                            raise ValueError("Group title must fit in 80 characters")
                        data["title"] = title or None
                elif page == "students":
                    data = {"name": field(form, "name")}
                    if not item:
                        data["group_id"] = ident(form["group_id"])
                elif page == "subjects":
                    data = {name: field(form, name) for name in ("code", "name_ky", "name_ru", "name_en")}
                elif page == "assignments":
                    data = {name: ident(form[name]) for name in ("group_id", "subject_id", "teacher_id")}
                else:
                    assignment_id = ident(form["assignment_id"])
                    assignment = rows(session, "assignments", id=f"eq.{assignment_id}")[0]
                    data = {"assignment_id": assignment_id, "group_id": assignment["group_id"],
                            "room": str(form.get("room", ""))[:100]}
                    for name in ("starts_at", "ends_at"):
                        value = datetime.fromisoformat(field(form, name))
                        if value.tzinfo is not None:
                            raise ValueError("Use local college time")
                        data[name] = value.replace(tzinfo=COLLEGE_ZONE).isoformat()
                session.call(f"/rest/v1/{page}", method="PATCH" if item else "POST",
                             params={"id": f"eq.{item}"} if item else None, data=data)
                if page == "students" and form.get("account_id") and item:
                    account_id = ident(form["account_id"])
                    profiles = rows(session, "profiles", id=f"eq.{account_id}", role="eq.student")
                    if not profiles:
                        raise ValueError("Choose an existing student account")
                    api("/rest/v1/students", method="PATCH", privileged=True, params={"id": f"eq.{item}"},
                        data={"account_id": account_id})
        else:
            raise HTTPException(404)
        return RedirectResponse(f"/{page}" + (f"?item={target}" if target else ""), status_code=303)
    except (ApiError, ValueError, KeyError, IndexError) as error:
        return render(req, page, session=session, error=str(error), status=400)
