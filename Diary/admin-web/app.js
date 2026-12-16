import { account, attachment, db, hasSession, rows, signIn, signOut, verifyAdmin } from "./api.js";

const app = document.querySelector("#app");
const editor = document.querySelector("#editor");
const notice = document.querySelector("#notice");
const sections = { groups: "Группы", accounts: "Аккаунты", journal: "Журнал", timetable: "Расписание", chats: "Чаты" };
const state = { page: "groups", group: "", q: "", order: "asc", role: "student", rosterQuery: "", subject: "", chat: "", chatType: "direct", sidebar: true };
const weekdays = ["Понедельник", "Вторник", "Среда", "Четверг", "Пятница"];
const roleLabel = { admin: "Директор", teacher: "Преподаватель", student: "Студент" };
const bishkek = "Asia/Bishkek";
const isoDate = new Intl.DateTimeFormat("sv-SE", { timeZone: bishkek, dateStyle: "short" });
const collegeDate = new Intl.DateTimeFormat("ru-RU", { timeZone: bishkek, day: "numeric", month: "short" });
const collegeTime = new Intl.DateTimeFormat("ru-RU", { timeZone: bishkek, hour: "2-digit", minute: "2-digit" });
const month = () => isoDate.format(new Date()).slice(0, 7);
let director;
let viewVersion = 0;
let closeNotice;
let revision;
let checkingRevision = false;
let groups = [];

const e = (value = "") => String(value ?? "").replace(/[&<>"']/g, (char) =>
  ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[char]);
const groupName = (group) => group?.title || group?.code || "Группа";
const groupTerms = (group) => [groupName(group), group.code, group.specialty].filter(Boolean).join(" ");
const groupDetails = (group) => [group?.code, group?.specialty].filter(Boolean).join(" · ");
const findGroup = () => groups.find((group) => group.id === state.group);
const selected = (value, current) => value === current ? " selected" : "";
const option = (value, label, current) => `<option value="${e(value)}"${selected(value, current)}>${e(label)}</option>`;
const selectInput = (label, name, choices) => `<label>${label}<select name="${name}" required>${choices}</select></label>`;
const input = (label, name, value = "", extra = "") => `<label>${label}<input name="${name}" value="${e(value)}" ${extra}></label>`;
const groupOptions = (current = "") => groups.map((g) => option(g.id, groupName(g), current)).join("");
const empty = (text) => `<p class="empty">${e(text)}</p>`;
const button = (label, attrs = "", type = "button") => `<button type="${type}" class="button" ${attrs}>${label}</button>`;
const row = (name, detail, action, html = "") => `<div class="item"><button type="button" class="item-link" ${action}>
  <strong>${e(name)}</strong><small>${e(detail)}</small></button>${html}</div>`;

function tell(message, error = false) {
  clearTimeout(closeNotice);
  notice.textContent = message;
  notice.classList.toggle("error", error);
  notice.hidden = false;
  closeNotice = setTimeout(() => { notice.hidden = true; }, 6500);
}

async function handleError(error) {
  if (error.status === 401 && director) {
    director = null;
    await signOut();
    loginScreen();
  }
  tell(error.message || "Операция недоступна", true);
}

function dialog(title, body, submit, label = "Сохранить", className = "") {
  if (editor.open) editor.close();
  editor.className = className;
  editor.innerHTML = `<form id="editor-form"><header><h2 id="dialog-title">${e(title)}</h2>
    <button class="icon" type="button" data-close aria-label="Закрыть">×</button></header>
    <div class="dialog-body">${body}</div>
    ${submit ? `<footer>${button(label, 'data-save', 'submit')}</footer>` : ""}</form>`;
  editor.querySelector("[data-close]").onclick = () => editor.close();
  editor.querySelector("form").onsubmit = (event) => {
    event.preventDefault();
    if (!submit) return;
    const form = event.currentTarget;
    const save = form.querySelector("[data-save]");
    save.disabled = true;
    Promise.resolve(submit(Object.fromEntries(new FormData(form)), form))
      .catch(handleError).finally(() => { save.disabled = false; });
  };
  editor.showModal();
}

editor.addEventListener("close", () => { if (!editor.open) editor.replaceChildren(); });

function loginScreen() {
  viewVersion++;
  app.innerHTML = `<main class="login"><form id="login"><div class="logo">D</div><h1>Diary</h1>
    <p>Вход в админку</p>${input("Логин", "login", "", 'required autocomplete="username"')}
    ${input("Пароль", "password", "", 'required type="password" autocomplete="current-password"')}
    ${button("Войти", "", "submit")}</form></main>`;
  app.querySelector("#login").onsubmit = async (event) => {
    event.preventDefault();
    const form = event.currentTarget;
    const submit = form.querySelector("button");
    const data = new FormData(form);
    submit.disabled = true;
    try {
      await signIn(data.get("login").trim().toLowerCase(), data.get("password"));
      director = await verifyAdmin();
      await navigate();
    } catch (error) {
      tell(error.message, true);
    } finally {
      submit.disabled = false;
    }
  };
}

function groupFilter() {
  return `<label class="group-search">Группа<input id="group-filter" type="search" placeholder="Найти группу" aria-controls="group">
    <select id="group" aria-label="Группа">${option("", "Выберите группу", state.group)}${groupOptions(state.group)}</select></label>`;
}

function search(label) {
  return `<div class="toolbar"><input id="list-search" type="search" placeholder="${label}" aria-label="${label}" value="${e(state.q)}">
    <select id="sort" aria-label="Сортировка">${option("asc", "По алфавиту", state.order)}${option("desc", "В обратном порядке", state.order)}</select></div>`;
}

function matches(value, query) {
  return value.toLocaleLowerCase("ru").includes(query.toLocaleLowerCase("ru").trim());
}

function shown(value, query = state.q) {
  return matches(value, query) ? "" : " hidden";
}

function ordered(list, title) {
  return [...list].sort((a, b) =>
    title(a).localeCompare(title(b), "ru", { numeric: true }) * (state.order === "desc" ? -1 : 1));
}

async function navigate(page = state.page) {
  if (page !== state.page) Object.assign(state, { q: "", order: "asc", chat: "" });
  state.page = page;
  const version = ++viewVersion;
  const title = sections[page];
  app.innerHTML = `<div class="layout${state.sidebar ? "" : " collapsed"}"><aside><div class="branding">
    <div class="logo">D</div><strong>Diary</strong><button class="icon" data-collapse aria-label="Меню" aria-expanded="${state.sidebar}">☰</button></div>
    <nav>${Object.entries(sections).map(([key, label]) => `<button data-page="${key}" aria-label="${label}" title="${label}" aria-current="${key === page ? "page" : "false"}"><span aria-hidden="true">${({groups:"▦", accounts:"◉", journal:"⊞", timetable:"▣", chats:"▤"})[key]}</span>${label}</button>`).join("")}</nav>
    <button class="logout" data-logout>Выйти</button></aside>
    <main class="main"><header class="top"><h1>${title}</h1><div class="top-actions">
      <p>${e(director.name)}</p>${button("Обновить", "data-retry")}</div></header>
    <section id="content" aria-busy="true"><p class="empty" role="status">Загрузка…</p></section></main></div>`;
  try {
    groups = await rows("groups", { order: "code,id" });
    if (version !== viewVersion) return;
    const html = await ({ groups: groupsView, accounts: accountsView, journal: journalView, timetable: timetableView, chats: chatsView })[page]();
    if (version !== viewVersion) return;
    const panel = document.querySelector("#content");
    panel.innerHTML = html;
    panel.setAttribute("aria-busy", "false");
    bindView(panel);
  } catch (error) {
    if (version === viewVersion) {
      document.querySelector("#content").innerHTML = empty(error.message) + button("Повторить", "data-retry");
      await handleError(error);
    }
  }
}

function filterGroup(event) {
  const query = event.currentTarget.value.toLocaleLowerCase("ru").trim();
  const select = document.querySelector("#group");
  select.innerHTML = option("", "Выберите группу", state.group) + groups
    .filter((g) => g.id === state.group || groupTerms(g).toLocaleLowerCase("ru").includes(query))
    .map((g) => option(g.id, groupName(g), state.group)).join("");
}

function bindView(panel) {
  panel.querySelector("#group-filter")?.addEventListener("input", filterGroup);
  panel.querySelector("#group")?.addEventListener("change", (event) => {
    Object.assign(state, { group: event.target.value, rosterQuery: "", subject: "", chat: "" });
    navigate();
  });
  for (const id of ["sort", "role", "subject", "period", "chatType"]) {
    panel.querySelector(`#${id}`)?.addEventListener("change", (event) => {
      const value = event.target.value;
      state[id === "sort" ? "order" : id] = value;
      if (id === "chatType") state.chat = "";
      if (id === "role") state.q = "";
      navigate();
    });
  }
  panel.querySelector("#list-search")?.addEventListener("input", (event) => {
    state.q = event.target.value;
    panel.querySelectorAll("[data-search]").forEach((node) => {
      node.hidden = !node.dataset.search.toLocaleLowerCase("ru").includes(state.q.toLocaleLowerCase("ru").trim());
    });
  });
  panel.querySelector("#student-search")?.addEventListener("input", (event) => {
    state.rosterQuery = event.target.value;
    for (const entry of panel.querySelectorAll("[data-roster]")) {
      entry.hidden = !matches(entry.dataset.roster, state.rosterQuery);
    }
  });
  panel.querySelector("#publish")?.addEventListener("submit", previewSchedule);
  panel.querySelector("#message")?.addEventListener("submit", sendMessage);
}

async function groupsView() {
  const group = findGroup();
  const names = ordered(groups, groupName);
  const index = `<div class="panel">${search("Название, код или специальность")}${names.map((g) =>
    `<div data-search="${e(groupTerms(g))}"${shown(groupTerms(g))}>${row(groupName(g), groupDetails(g),
      `data-group="${g.id}"${g.id === state.group ? ' aria-current="true"' : ""}`)}</div>`).join("") || empty("Групп пока нет")}</div>`;
  if (!group) return button("Создать группу", "data-new-group") + index;
  const [students, assignments] = await Promise.all([
    rows("students", { group_id: `eq.${group.id}`, order: "name,id" }),
    rows("assignments", { group_id: `eq.${group.id}`, select: "*,subjects(name_ru),profiles(name)" }),
  ]);
  const current = students.filter((s) => !s.enrollment_ended_at);
  const former = students.filter((s) => s.enrollment_ended_at);
  const studentRows = (list) => list.map((s) => {
    const terms = [s.name, s.student_number].filter(Boolean).join(" ");
    return `<div data-roster="${e(terms)}"${shown(terms, state.rosterQuery)}>${row(s.name, s.student_number, `data-student="${s.id}"`)}</div>`;
  }).join("");
  return `<div class="split">${index}<div class="stack"><section class="panel"><div class="bar"><h2>${e(groupName(group))}</h2>
    ${button("Изменить", "data-edit-group")}${button("Создать группу", "data-new-group")}</div>
    ${group.specialty ? `<p class="group-specialty">${e(group.specialty)}</p>` : ""}
    <div class="bar"><h3>Студенты · ${current.length}</h3>${button("Зачислить", 'data-new-account="student"')}</div>
    ${students.length ? `<input class="student-search" id="student-search" type="search" aria-label="Найти студента в группе"
      placeholder="Имя, фамилия или номер студента" value="${e(state.rosterQuery)}">` : ""}
    ${studentRows(current) || empty("Нет зачисленных студентов")}
    ${former.length ? `<details><summary>История состава · ${former.length}</summary>${studentRows(former)}</details>` : ""}
    </section><section class="panel"><div class="bar"><h2>Преподаватели</h2>${button("Назначить", "data-new-assignment")}</div>
    ${assignments.filter((a) => a.active).map((a) => row(a.profiles?.name, a.subjects?.name_ru, `data-assignment="${a.id}"`)).join("") ||
    empty("Нет активных назначений")}</section></div></div>`;
}

function editGroup(existing) {
  dialog(existing ? "Редактировать группу" : "Создать группу",
    input("Название", "title", existing?.title, "required maxlength=80") + input("Код", "code", existing?.code, "required maxlength=40") +
    input("Специальность", "specialty", existing?.specialty, existing ? "maxlength=120" : "required maxlength=120"),
    async (body) => {
      await db("groups", { method: existing ? "PATCH" : "POST", query: { id: existing ? `eq.${existing.id}` : undefined },
        body: { title: body.title.trim(), code: body.code.trim(), specialty: body.specialty.trim() || null } });
      editor.close();
      await navigate();
    });
}

async function editStudent(id) {
  const [student] = await db("students", { query: { id: `eq.${id}` } });
  const canEnd = !student.enrollment_ended_at;
  const group = groups.find((item) => item.id === student.group_id);
  dialog(student.name, `<dl class="student-details"><dt>Группа</dt><dd>${e(groupName(group))}</dd>
    <dt>Специальность</dt><dd>${e(group?.specialty || "Не указана")}</dd></dl>
    ${student.account_id ? button("Редактировать аккаунт", `data-account="${student.account_id}"`) : ""}
    ${canEnd ? "<p>Оценки и посещаемость останутся в журнале группы.</p>" :
      `<p>Зачисление завершено ${e(collegeDate.format(new Date(student.enrollment_ended_at)))}</p>`}`,
    canEnd ? async () => {
      await db("rpc/diary_end_enrollment", { method: "POST", body: { student: id } });
      editor.close();
      await navigate();
    } : null, "Завершить зачисление");
}

async function assignmentDialog(id) {
  if (id) {
    const [a] = await db("assignments", { query: { id: `eq.${id}`, select: "*,profiles(name),subjects(name_ru)" } });
    return dialog(a.profiles.name, `<p>${e(a.subjects.name_ru)} · ${e(groupName(findGroup()))}</p><p>Старые занятия и оценки сохранятся.</p>`,
      async () => {
        await db("rpc/diary_end_assignment", { method: "POST", body: { assignment: id } });
        editor.close();
        await navigate();
      }, "Снять назначение");
  }
  const [teachers, subjects] = await Promise.all([
    rows("profiles", { role: "eq.teacher", active: "eq.true", order: "name,id" }),
    rows("subjects", { order: "name_ru,id" }),
  ]);
  dialog("Назначить преподавателя",
    selectInput("Преподаватель", "teacher_id", teachers.map((p) => option(p.id, p.name)).join("")) +
    selectInput("Предмет", "subject_id", subjects.map((s) => option(s.id, s.name_ru)).join("")),
    async (body) => {
      await db("assignments", { method: "POST", body: { ...body, group_id: state.group } });
      editor.close();
      await navigate();
    });
}

async function accountsView() {
  const roles = Object.entries(roleLabel).filter(([key]) => key !== "admin");
  const toolbar = `<div class="bar">${button("Добавить студента", 'data-new-account="student"')}
    ${button("Добавить преподавателя", 'data-new-account="teacher"')}
    <select id="role" aria-label="Роль">${roles.map(([key, label]) => option(key, label, state.role)).join("")}</select></div>`;

  const studentRole = state.role === "student";
  const groupFilterBar = studentRole ? `<div class="toolbar">${groupFilter()}</div>` : "";
  if (studentRole && !state.group) return toolbar + groupFilterBar + empty("Выберите группу, чтобы открыть аккаунты студентов");

  const found = studentRole ? (await rows("students", {
    group_id: `eq.${state.group}`, account_id: "not.is.null", enrollment_ended_at: "is.null",
    select: "id,student_number,profiles(id,name,role,active,must_change_password)",
  })).flatMap((student) => student.profiles ? [{ ...student.profiles, student_number: student.student_number }] : [])
    : await rows("profiles", { order: "name,id", role: "eq.teacher" });
  const people = ordered(found, (p) => p.name);
  return toolbar + groupFilterBar + `<div class="panel">${search(studentRole ? "Найти студента в группе" : "Найти преподавателя")}
    ${people.map((p) => {
      const terms = [p.name, p.student_number].filter(Boolean).join(" ");
      return `<div data-search="${e(terms)}"${shown(terms)}>${row(p.name,
        [p.student_number, p.active ? "" : "Доступ отключён", p.must_change_password ? "Ожидает смены пароля" : ""].filter(Boolean).join(" · "),
        `data-account="${p.id}"`)}</div>`;
    }).join("") || empty("Аккаунтов нет")}</div>`;
}

function credentials(title, result) {
  dialog(title, `<dl><dt>Логин</dt><dd><code>${e(result.login)}</code></dd>
    <dt>Пароль</dt><dd><code>${e(result.password)}</code></dd></dl>`);
}

function createAccount(role) {
  dialog(role === "student" ? "Зачислить студента" : "Добавить преподавателя",
    input("Имя и фамилия", "name", "", "required maxlength=120") + input("Логин", "login", "", "required maxlength=64") +
    input("Пароль", "password", "", 'type="password" maxlength=64 autocomplete="new-password" placeholder="Сгенерировать автоматически"') +
    (role === "student" ? selectInput("Группа", "group_id", groupOptions(state.group)) : ""),
    async (body) => {
      const result = await account("create", { ...body, role });
      credentials("Аккаунт создан", result);
      await navigate();
    }, "Создать");
}

async function editAccount(id) {
  const [profile] = await db("profiles", { query: { id: `eq.${id}` } });
  if (profile.role === "admin") return dialog(profile.name, "<p>Директор</p>");
  const [detail, memberships] = await Promise.all([
    account("details", { id }),
    profile.role === "student" ? db("students", { query: { select: "group_id,enrollment_ended_at", account_id: `eq.${id}` } }) : [],
  ]);
  const membership = memberships[0];
  const group = groups.find((item) => item.id === membership?.group_id);
  const membershipDetails = group ? `<dl class="student-details"><dt>${membership.enrollment_ended_at ? "Прежняя группа" : "Группа"}</dt>
    <dd>${e(groupName(group))}</dd><dt>Специальность</dt><dd>${e(group.specialty || "Не указана")}</dd></dl>` : "";
  dialog(profile.name, membershipDetails +
    input("Имя и фамилия", "name", profile.name, "required maxlength=120") +
    input("Логин", "login", detail.login, "required maxlength=64") +
    `<label class="check"><input type="checkbox" name="active"${profile.active ? " checked" : ""}> Доступ включён</label>
    ${profile.active ? button("Сбросить пароль", `data-reset="${id}"`) : ""}`,
    async (body) => {
      await account("update", { ...body, id, active: body.active === "on" });
      editor.close();
      await navigate();
    });
}

function resetPassword(id) {
  dialog("Сброс пароля", input("Временный пароль", "password", "",
    'type="password" maxlength=64 autocomplete="new-password" placeholder="Сгенерировать автоматически"') +
    "<p>Пользователь задаст свой пароль при следующем входе.</p>", async (body) => {
    credentials("Временный пароль", await account("reset", { ...body, id }));
    await navigate();
  }, "Выдать временный пароль");
}

let cellRecords = new Map();

async function journalView() {
  const filters = groupFilter();
  if (!state.group) return `<div class="toolbar">${filters}</div>${empty("Выберите группу, чтобы открыть журнал")}`;
  const period = state.period || month();
  const nextMonth = new Date(`${period}-15T12:00:00Z`);
  nextMonth.setUTCMonth(nextMonth.getUTCMonth() + 1);
  const [assignments, students] = await Promise.all([
    rows("assignments", { group_id: `eq.${state.group}`, select: "id,subject_id,subjects(name_ru)" }),
    rows("students", { group_id: `eq.${state.group}`, order: "name,id" }),
  ]);
  const subjects = [...new Map(assignments.map((a) => [a.subject_id, a.subjects.name_ru]))];
  subjects.sort((a, b) => a[1].localeCompare(b[1], "ru"));
  const subject = state.subject || subjects[0]?.[0];
  const toolbar = `<div class="toolbar">${filters}<label>Предмет<select id="subject">${subjects
    .map(([id, name]) => option(id, name, subject)).join("")}</select></label>
    <label>Период<input type="month" id="period" value="${e(period)}"></label></div>`;
  if (!subject) return toolbar + empty("У группы нет предметов");
  const ids = assignments.filter((a) => a.subject_id === subject).map((a) => a.id);
  if (!ids.length) return toolbar + empty("Выберите предмет");
  const lessons = await rows("lessons", { group_id: `eq.${state.group}`, order: "starts_at,id",
    assignment_id: `in.(${ids.join(",")})`, starts_at: `gte.${period}-01T00:00:00+06:00`,
    and: `(starts_at.lt.${nextMonth.toISOString().slice(0, 7)}-01T00:00:00+06:00)` });
  if (!lessons.length) return toolbar + empty("За этот месяц занятий нет");
  const batches = [];
  for (let i = 0; i < lessons.length; i += 75) batches.push(lessons.slice(i, i + 75));
  const marks = (await Promise.all(batches.map((batch) => rows("marks", {
    group_id: `eq.${state.group}`, lesson_id: `in.(${batch.map((l) => l.id).join(",")})`, order: "student_id,lesson_id",
  })))).flat();
  const byCell = new Map(marks.map((m) => [`${m.student_id}:${m.lesson_id}`, m]));
  const records = new Map();
  const columns = lessons.map((l) => `<th scope="col">${e(collegeDate.format(new Date(l.starts_at)))}
    <small>${e(collegeTime.format(new Date(l.starts_at)))}</small></th>`).join("");
  const roster = students.filter((s) => !s.enrollment_ended_at || lessons.some((l) =>
    new Date(l.starts_at) <= new Date(s.enrollment_ended_at) || byCell.has(`${s.id}:${l.id}`)));
  const tableRows = roster.map((s) => `<tr><th scope="row">${e(s.name)}</th>${lessons.map((l) => {
    const key = `${s.id}:${l.id}`;
    const value = byCell.get(key);
    if (s.enrollment_ended_at && new Date(l.starts_at) > new Date(s.enrollment_ended_at) && !value) {
      return '<td class="unavailable">·</td>';
    }
    records.set(key, { s, l, value });
    const grade = value?.grade ?? "";
    const attendance = value?.attendance === "absent" ? "НБ" : value?.attendance === "present" ? "✓" : "";
    const description = [s.name, collegeDate.format(new Date(l.starts_at)), grade, attendance].filter(Boolean).join(", ");
    return `<td><button type="button" class="cell${attendance === "НБ" ? " absent" : ""}" data-cell="${key}"
      aria-label="${e(description)}">${[grade, attendance].filter(Boolean).join(" ") || "·"}</button></td>`;
  }).join("")}</tr>`).join("");
  cellRecords = records;
  return toolbar + `<div class="grid-wrap"><table class="journal"><thead><tr><th scope="col">Студент</th>${columns}</tr></thead>
    <tbody>${tableRows}</tbody></table></div>`;
}

async function editCell(key) {
  const { s, l, value } = cellRecords.get(key);
  const audit = await db("mark_audit", { query: { lesson_id: `eq.${l.id}`, student_id: `eq.${s.id}`,
    select: "changed_at,new_value,profiles(name)", order: "changed_at.desc,id.desc", limit: 20 } });
  const history = audit.length ? `<details><summary>История изменений</summary><ul>${audit.map((item) => `<li>
    ${e(collegeDate.format(new Date(item.changed_at)))} · ${e(item.profiles?.name || "Аккаунт удалён")} ·
    ${e(item.new_value ? [item.new_value.grade, { absent: "НБ", present: "Присутствует" }[item.new_value.attendance]].filter(Boolean).join(" · ") : "Запись очищена")}</li>`).join("")}</ul></details>` : "";
  dialog(s.name, `<p>${e(collegeDate.format(new Date(l.starts_at)))} · ${e(collegeTime.format(new Date(l.starts_at)))}</p>
    <fieldset><legend>Оценка</legend><div class="segments">${["", 2, 3, 4, 5].map((g) => `<label><input type="radio" name="grade" value="${g}"
    ${g === (value?.grade ?? "") ? "checked" : ""}><span>${g || "—"}</span></label>`).join("")}</div></fieldset>
    <fieldset><legend>Посещаемость</legend><div class="segments">${[["", "—"], ["present", "Присутствует"], ["absent", "НБ"]].map(([v, name]) =>
      `<label><input type="radio" name="attendance" value="${v}" ${v === (value?.attendance ?? "") ? "checked" : ""}><span>${name}</span></label>`).join("")}</div></fieldset>${history}`,
    async (body) => {
      if (!body.grade && !body.attendance) {
        if (value) await db("marks", { method: "DELETE", query: { lesson_id: `eq.${l.id}`, student_id: `eq.${s.id}` } });
      } else {
        await db("marks", { method: "POST", query: { on_conflict: "lesson_id,student_id" },
          prefer: "resolution=merge-duplicates", body: { lesson_id: l.id, student_id: s.id, group_id: l.group_id,
            grade: body.grade ? Number(body.grade) : null, attendance: body.attendance || null } });
      }
      editor.close();
      await navigate();
    }, "Сохранить", "cell-dialog");
}

async function timetableView() {
  const assignments = state.group ? await rows("assignments", { group_id: `eq.${state.group}`, active: "eq.true",
    select: "id,subjects(name_ru),profiles(name)" }) : [];
  const idx = new Map(assignments.map((a) => [a.id, a]));
  const slots = idx.size ? await rows("diary_week_slots", {
    assignment_id: `in.(${[...idx.keys()].join(",")})`, order: "weekday,start_time,id",
  }) : [];
  const published = state.group ? await db("lessons", { query: {
    group_id: `eq.${state.group}`, starts_at: `gte.${isoDate.format(new Date())}T00:00:00+06:00`,
    order: "starts_at,id", limit: 30, select: "id,starts_at,ends_at,room,assignments(subjects(name_ru))",
  } }) : [];
  return `<div class="toolbar">${groupFilter()}${state.group ? button("Добавить в шаблон", "data-new-slot") : ""}</div>
  ${state.group ? `<div class="week">${weekdays.map((day, i) => `<section class="panel"><h3>${day}</h3>${slots.filter((s) => s.weekday === i + 1)
    .map((s) => row(idx.get(s.assignment_id)?.subjects.name_ru, `${s.start_time.slice(0,5)}–${s.end_time.slice(0,5)} · ${s.room || "—"}`, `data-slot="${s.id}"`))
    .join("") || empty("Свободно")}</section>`).join("")}</div>` : ""}
  <form id="publish" class="panel publish"><h2>Публикация</h2><div class="toolbar">
    ${input("Начало периода", "first_day", isoDate.format(new Date()), 'type="date" required')}
    ${input("Конец периода", "last_day", isoDate.format(new Date()), 'type="date" required')}
    <label>Группы<select name="publish_group" required multiple size="3">${option("all", "Все группы", state.group || "all")}
      ${groupOptions(state.group)}</select></label>
    ${button("Предпросмотр", "", "submit")}</div></form>
    ${state.group ? `<section class="panel"><h2>Ближайшие опубликованные занятия</h2>${published.map((l) => row(
      l.assignments?.subjects?.name_ru, `${collegeDate.format(new Date(l.starts_at))} · ${collegeTime.format(new Date(l.starts_at))} · ${l.room || "—"}`,
      `data-lesson="${l.id}"`)).join("") || empty("Предстоящих занятий нет")}</section>` : ""}`;
}

async function editSlot(id) {
  const assignments = await rows("assignments", { group_id: `eq.${state.group}`, active: "eq.true",
    select: "id,subjects(name_ru),profiles(name)" });
  if (!assignments.length) return tell("Сначала назначьте преподавателя на предмет", true);
  const [slot] = id ? await db("diary_week_slots", { query: { id: `eq.${id}` } }) : [];
  dialog(slot ? "Изменить занятие" : "Добавить занятие",
    selectInput("Предмет и преподаватель", "assignment_id", assignments.map((a) =>
      option(a.id, `${a.subjects.name_ru} · ${a.profiles.name}`, slot?.assignment_id)).join("")) +
    selectInput("День", "weekday", weekdays.map((w, i) => option(i + 1, w, slot?.weekday)).join("")) +
    input("Начало", "start_time", slot?.start_time?.slice(0, 5), 'type="time" required') +
    input("Конец", "end_time", slot?.end_time?.slice(0, 5), 'type="time" required') +
    input("Кабинет", "room", slot?.room, "maxlength=100") +
    (slot ? button("Удалить из шаблона", `data-remove-slot="${slot.id}"`) : ""),
    async (body) => {
      await db("diary_week_slots", { method: slot ? "PATCH" : "POST", query: { id: slot ? `eq.${slot.id}` : undefined },
        body: { ...body, weekday: Number(body.weekday), room: body.room.trim() } });
      editor.close();
      await navigate();
    });
}

async function editLesson(id) {
  const [lesson] = await db("lessons", { query: { id: `eq.${id}`, select: "*,assignments(subjects(name_ru))" } });
  const local = (time) => `${isoDate.format(new Date(time))}T${collegeTime.format(new Date(time))}`;
  dialog(lesson.assignments.subjects.name_ru,
    input("Начало", "start", local(lesson.starts_at), 'type="datetime-local" required') +
    input("Конец", "end", local(lesson.ends_at), 'type="datetime-local" required') +
    input("Кабинет", "room", lesson.room, "maxlength=100"),
    async (body) => {
      await db("rpc/diary_reschedule_lesson", { method: "POST", body: { lesson: id, new_start: `${body.start}+06:00`,
        new_end: `${body.end}+06:00`, new_room: body.room.trim() } });
      editor.close();
      await navigate();
    });
}

async function previewSchedule(event) {
  event.preventDefault();
  const form = event.currentTarget;
  const submit = form.querySelector("button");
  const values = new FormData(form);
  const selection = values.getAll("publish_group");
  const data = { first_day: values.get("first_day"), last_day: values.get("last_day"),
    groups_selected: selection.includes("all") ? groups.map((g) => g.id) : selection };
  submit.disabled = true;
  try {
    const count = await db("rpc/diary_publish_week", { method: "POST", body: { ...data, preview: true } });
    dialog("Публикация расписания", `<p>Период ${e(data.first_day)} — ${e(data.last_day)}.</p>
      <p>Групп ${data.groups_selected.length}. Новых занятий ${count}.</p>${count ? "" : "<p>Добавлять нечего.</p>"}`,
      count ? async () => {
        const inserted = await db("rpc/diary_publish_week", { method: "POST", body: { ...data, preview: false } });
        editor.close();
        tell(`Опубликовано занятий — ${inserted}`);
      } : null, "Опубликовать");
  } catch (error) {
    await handleError(error);
  } finally {
    submit.disabled = false;
  }
}

async function chatsView() {
  const filters = `<div class="toolbar">${groupFilter()}<label>Переписка<select id="chatType">${option("direct", "Личные", state.chatType)}
    ${option("group", "Групповые", state.chatType)}</select></label></div>`;
  const group = findGroup();
  const isGroup = state.chatType === "group";
  const target = isGroup ? group?.id : state.chat;
  const table = isGroup ? "group_messages" : "messages";
  const ref = isGroup ? "group_id" : "conversation_id";
  let conversations = [];
  if (!isGroup) {
    const all = await rows("conversations", { select: "*,teacher:profiles!teacher_id(name),other:profiles!other_id(name)" });
    if (group) {
      const [students, assignments] = await Promise.all([
        rows("students", { group_id: `eq.${group.id}`, select: "id,account_id" }),
        rows("assignments", { group_id: `eq.${group.id}`, select: "id,teacher_id" }),
      ]);
      const studentIds = new Set(students.map((s) => s.account_id));
      const teachers = new Set(assignments.map((a) => a.teacher_id));
      conversations = all.filter((chat) => studentIds.has(chat.other_id) ||
        chat.other_id === director.id && teachers.has(chat.teacher_id));
    } else conversations = all;
  }
  const current = conversations.find((chat) => chat.id === target);
  const canRead = target && (isGroup || current);
  const messages = canRead ? await db(table, { query: { [ref]: `eq.${target}`, select: "*,profiles(name)",
    order: "sent_at.desc,id.desc", limit: 200 } }) : [];
  const canWrite = isGroup ? canRead : current?.other_id === director.id;
  const messageView = messages.reverse().map((m) => `<article class="message"><header><strong>${e(m.profiles?.name || "Участник")}</strong>
    <small>${e(collegeDate.format(new Date(m.sent_at)))} ${e(collegeTime.format(new Date(m.sent_at)))}</small></header>
    ${m.body ? `<p>${e(m.body)}</p>` : ""}${m.file_path ? button(e(m.file_name), `data-file="${e(m.file_path)}"`) : ""}</article>`).join("");
  const list = isGroup ? "" : `<section class="panel chat-list">${button("Написать преподавателю", "data-new-chat")}
    ${conversations.map((c) => row(c.teacher?.name, c.other?.name, `data-chat="${c.id}"`)).join("") || empty("Личных чатов нет")}</section>`;
  return filters + `<div class="${isGroup ? "stack" : "split"}">${list}<section class="panel stack">${canRead ?
    `<h2>${e(isGroup ? groupName(group) : current.teacher?.name)}</h2><div class="messages">${messageView || empty("Сообщений пока нет")}</div>
    ${canWrite ? `<form id="message" data-id="${target}" data-type="${table}" class="toolbar">
      <label>Сообщение<textarea name="body" required maxlength="4000" rows="2"></textarea></label>
      ${button("Отправить", "", "submit")}</form>` : ""}` : empty(isGroup ? "Выберите группу" : "Выберите переписку")}</section></div>`;
}

async function openChat() {
  const contacts = await db("rpc/chat_contacts", { method: "POST", body: {} });
  dialog("Личный чат", selectInput("Преподаватель", "contact_id", contacts.map((c) => option(c.id, c.name)).join("")),
    async (body) => {
      state.chat = await db("rpc/open_chat", { method: "POST", body });
      state.group = "";
      editor.close();
      await navigate();
    }, "Открыть");
}

async function sendMessage(event) {
  event.preventDefault();
  const form = event.currentTarget;
  const submit = form.querySelector("button");
  const table = form.dataset.type;
  const ref = table === "group_messages" ? "group_id" : "conversation_id";
  submit.disabled = true;
  try {
    await db(table, { method: "POST", body: { sender_id: director.id, [ref]: form.dataset.id,
      body: new FormData(form).get("body").trim() } });
    await navigate();
  } catch (error) {
    await handleError(error);
  } finally {
    submit.disabled = false;
  }
}

async function onAction(button) {
  const action = button.dataset;
  if (action.page) return navigate(action.page);
  if ("logout" in action) {
    if (editor.open) editor.close();
    director = null;
    revision = undefined;
    const result = signOut();
    loginScreen();
    return result;
  }
  if ("collapse" in action) {
    state.sidebar = !state.sidebar;
    button.setAttribute("aria-expanded", String(state.sidebar));
    app.querySelector(".layout").classList.toggle("collapsed", !state.sidebar);
    return;
  }
  if (action.group) {
    Object.assign(state, { group: action.group, rosterQuery: "", subject: "" });
    return navigate();
  }
  if (action.newAccount) return createAccount(action.newAccount);
  if (action.account) return editAccount(action.account);
  if (action.reset) return resetPassword(action.reset);
  if ("newGroup" in action || "editGroup" in action) return editGroup("editGroup" in action ? findGroup() : null);
  if ("newAssignment" in action || action.assignment) return assignmentDialog(action.assignment);
  if (action.student) return editStudent(action.student);
  if (action.cell) return editCell(action.cell);
  if (action.lesson) return editLesson(action.lesson);
  if ("newSlot" in action || action.slot) return editSlot(action.slot);
  if (action.removeSlot) {
    await db("diary_week_slots", { method: "DELETE", query: { id: `eq.${action.removeSlot}` } });
    editor.close();
    return navigate();
  }
  if ("newChat" in action) return openChat();
  if (action.chat) {
    state.chat = action.chat;
    return navigate();
  }
  if (action.file) {
    const link = document.createElement("a");
    link.href = await attachment(action.file);
    link.target = "_blank";
    link.rel = "noopener noreferrer";
    link.click();
  }
  if ("retry" in action) return navigate();
}

document.body.addEventListener("click", (event) => {
  const button = event.target.closest("button");
  if (button && Object.keys(button.dataset).length) onAction(button).catch(handleError);
});

async function refreshIfChanged() {
  if (!director || checkingRevision || document.hidden || editor.open ||
    document.activeElement?.matches("input, select, textarea") ||
    document.querySelector('#content[aria-busy="true"]')) return;
  checkingRevision = true;
  const user = director.id;
  const version = viewVersion;
  try {
    const [sync] = await db("diary_sync", { query: { select: "revision", id: "eq.true" } });
    if (!sync || director?.id !== user || version !== viewVersion) return;
    const changed = revision !== undefined && revision !== sync.revision;
    revision = sync.revision;
    if (changed && !editor.open && !document.activeElement?.matches("input, select, textarea")) await navigate();
  } catch (error) {
    if (error.status === 401) await handleError(error);
  } finally {
    checkingRevision = false;
  }
}

document.addEventListener("visibilitychange", refreshIfChanged);
setInterval(refreshIfChanged, 12_000);

if (hasSession()) {
  try {
    director = await verifyAdmin();
    await navigate();
  } catch (error) {
    loginScreen();
    tell(error.message, true);
  }
} else loginScreen();
