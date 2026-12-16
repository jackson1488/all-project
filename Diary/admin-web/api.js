import { supabaseUrl, publishableKey } from "./config.js";

const storageKey = "diary.admin.session";
let session = JSON.parse(sessionStorage.getItem(storageKey) || "null");
let refreshing;

function store(value) {
  session = value;
  if (value) sessionStorage.setItem(storageKey, JSON.stringify(value));
  else sessionStorage.removeItem(storageKey);
}

async function request(path, { method = "GET", body, token, prefer, query } = {}) {
  const url = new URL(path, supabaseUrl);
  for (const [key, value] of Object.entries(query || {})) {
    if (value !== undefined) url.searchParams.set(key, value);
  }
  const headers = { apikey: publishableKey };
  if (token) headers.Authorization = `Bearer ${token}`;
  if (prefer) headers.Prefer = prefer;
  if (body !== undefined) headers["Content-Type"] = "application/json";
  const result = await fetch(url, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  const data = await result.json().catch(() => null);
  if (!result.ok) {
    const problem = new Error(data?.error_description || data?.msg || data?.message || data?.error || "Запрос не выполнен");
    problem.status = result.status;
    throw problem;
  }
  return data;
}

export async function signIn(login, password) {
  const email = login.includes("@") ? login : `${login}@diary.example`;
  store(await request("/auth/v1/token", { method: "POST", body: { email, password }, query: { grant_type: "password" } }));
}

export async function signOut() {
  const token = session?.access_token;
  store(null);
  if (token) await request("/auth/v1/logout", { method: "POST", query: { scope: "local" }, token }).catch(() => {});
}

async function token() {
  if (!session) throw Object.assign(new Error("Войдите в админку"), { status: 401 });
  if (session.expires_at > Date.now() / 1000 + 45) return session.access_token;
  if (!refreshing) {
    const previous = session;
    refreshing = request("/auth/v1/token", { method: "POST", query: { grant_type: "refresh_token" },
      body: { refresh_token: previous.refresh_token } })
      .then((value) => { if (previous === session) store(value); })
      .catch((error) => { if (previous === session && error.status < 500) store(null); throw error; })
      .finally(() => { refreshing = null; });
  }
  await refreshing;
  if (!session) throw Object.assign(new Error("Войдите в админку"), { status: 401 });
  return session.access_token;
}

export async function db(table, options = {}) {
  return request(`/rest/v1/${table}`, { ...options, token: await token() });
}

export async function rows(table, query = {}) {
  const pageSize = 500;
  const data = [];
  let offset = 0;
  for (;;) {
    const page = await db(table, { query: { order: "id", ...query, offset, limit: pageSize } });
    data.push(...page);
    if (page.length < pageSize) return data;
    offset += pageSize;
  }
}

export async function verifyAdmin() {
  await token();
  const [profile] = await db("profiles", { query: { id: `eq.${session.user.id}`, select: "id,name,role,active,must_change_password" } });
  if (!profile?.active || profile.role !== "admin" || profile.must_change_password) {
    await signOut();
    throw Object.assign(new Error("Войдите под аккаунтом директора"), { status: 403 });
  }
  return profile;
}

export function hasSession() {
  return Boolean(session);
}

export async function account(action, body = {}) {
  return request("/functions/v1/diary-admin", { method: "POST", body: { action, ...body }, token: await token() });
}

export async function attachment(path) {
  const signed = await request(`/storage/v1/object/sign/diary-documents/${path.split("/").map(encodeURIComponent).join("/")}`,
    { method: "POST", body: { expiresIn: 60 }, token: await token() });
  return `${supabaseUrl}/storage/v1${signed.signedURL}`;
}
