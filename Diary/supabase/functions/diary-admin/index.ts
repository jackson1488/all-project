const headers = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Cache-Control": "no-store",
  "Content-Type": "application/json; charset=utf-8",
};

class RequestError extends Error {
  readonly status: number;
  constructor(message: string, status: number) {
    super(message);
    this.status = status;
  }
}

function key(name: string, legacy: string) {
  const named = JSON.parse(Deno.env.get(name) || "{}");
  return named.default || Deno.env.get(legacy);
}

function response(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { headers, status });
}

function field(value: unknown, max: number) {
  if (typeof value !== "string" || !value.trim() || value.trim().length > max) {
    throw new RequestError("Проверьте заполнение полей", 400);
  }
  return value.trim();
}

function id(value: unknown) {
  const valueId = field(value, 36);
  if (!/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/i.test(valueId)) {
    throw new RequestError("Неверный идентификатор", 400);
  }
  return valueId;
}

function username(value: unknown) {
  const name = field(value, 64).toLowerCase();
  if (name.length < 2 || !/^[a-z0-9][a-z0-9_-]*(?:\.[a-z0-9][a-z0-9_-]*)*$/.test(name)) {
    throw new RequestError("Логин от 2 символов, латиницей, с цифрами, точками, дефисами или подчёркиваниями", 400);
  }
  return `${name}@diary.example`;
}

function temporaryPassword(value: unknown) {
  if (value !== undefined && value !== "" && typeof value !== "string") {
    throw new RequestError("Неверный пароль", 400);
  }
  const password = value || Array.from(crypto.getRandomValues(new Uint8Array(16)),
    (byte) => byte.toString(16).padStart(2, "0")).join("");
  if (typeof password !== "string" || password.length < 12 || password.length > 64 ||
      new TextEncoder().encode(password).length > 72) {
    throw new RequestError("Пароль должен содержать 12–64 символа и занимать до 72 байт", 400);
  }
  return password;
}

async function api(path: string, apiKey: string, method = "GET", data?: unknown, authorization?: string) {
  const auth = authorization || (apiKey.startsWith("eyJ") ? `Bearer ${apiKey}` : "");
  const requestHeaders: Record<string, string> = { apikey: apiKey, "Content-Type": "application/json" };
  if (auth) requestHeaders.Authorization = auth;
  const result = await fetch(`${Deno.env.get("SUPABASE_URL")}${path}`, {
    method, headers: requestHeaders, body: data === undefined ? undefined : JSON.stringify(data),
  });
  const body = await result.text();
  if (!result.ok) {
    const error = body ? JSON.parse(body) : {};
    throw new RequestError(error.message || error.msg || "Операция Supabase отклонена", result.status);
  }
  return body ? JSON.parse(body) : null;
}

Deno.serve(async (request: Request) => {
  if (request.method === "OPTIONS") return new Response(null, { headers, status: 204 });
  if (request.method !== "POST") return response({ error: "Метод не поддерживается" }, 405);

  try {
    const authorization = request.headers.get("Authorization");
    if (!authorization?.startsWith("Bearer ")) throw new RequestError("Войдите в админку", 401);
    const publicKey = key("SUPABASE_PUBLISHABLE_KEYS", "SUPABASE_ANON_KEY");
    const secretKey = key("SUPABASE_SECRET_KEYS", "SUPABASE_SERVICE_ROLE_KEY");
    if (!publicKey || !secretKey) throw new RequestError("Ключи Supabase не настроены", 503);
    const caller = await api("/auth/v1/user", publicKey, "GET", undefined, authorization);
    const [admin] = await api(`/rest/v1/profiles?select=role,active,must_change_password&id=eq.${id(caller.id)}`,
      publicKey, "GET", undefined, authorization);
    if (admin?.role !== "admin" || !admin.active || admin.must_change_password) {
      throw new RequestError("Требуется доступ администратора", 403);
    }

    const body = await request.json();
    if (body.action === "create") {
      const role = body.role;
      if (role !== "student" && role !== "teacher") throw new RequestError("Выберите роль", 400);
      const name = field(body.name, 120);
      const email = username(body.login);
      const password = temporaryPassword(body.password);
      const groupId = role === "student" ? id(body.group_id) : null;
      if (groupId) {
        const group = await api(`/rest/v1/groups?select=id&id=eq.${groupId}`, publicKey, "GET", undefined, authorization);
        if (!group.length) throw new RequestError("Группа не найдена", 400);
      }

      const user = await api("/auth/v1/admin/users", secretKey, "POST", { email, password, email_confirm: true });
      try {
        await api("/rest/v1/profiles", secretKey, "POST", { id: user.id, name, role });
        if (groupId) await api("/rest/v1/students", secretKey, "POST", { group_id: groupId, account_id: user.id, name });
      } catch (error) {
        await api(`/auth/v1/admin/users/${user.id}`, secretKey, "DELETE");
        throw error;
      }
      return response({ id: user.id, login: email.split("@")[0], password });
    }

    const target = id(body.id);
    const [profile] = await api(`/rest/v1/profiles?select=role,active&id=eq.${target}`,
      publicKey, "GET", undefined, authorization);
    if (!profile || !["student", "teacher"].includes(profile.role)) {
      throw new RequestError("Выберите аккаунт студента или преподавателя", 404);
    }

    const userPath = `/auth/v1/admin/users/${target}`;
    if (body.action === "details") {
      const user = await api(userPath, secretKey);
      return response({ login: user.email.replace(/@diary\.example$/, "") });
    }
    if (body.action === "reset" && profile.active) {
      const password = temporaryPassword(body.password);
      const user = await api(userPath, secretKey, "PUT", {
        password, app_metadata: { diary_password_reset: crypto.randomUUID() },
      });
      return response({ login: user.email.replace(/@diary\.example$/, ""), password });
    }
    if (body.action === "update" && typeof body.active === "boolean") {
      const name = field(body.name, 120);
      const user = await api(userPath, secretKey);
      const email = body.login === user.email.replace(/@diary\.example$/, "") ? user.email : username(body.login);
      if (email !== user.email) await api(userPath, secretKey, "PUT", { email, email_confirm: true });
      await api(`/rest/v1/rpc/diary_update_account`, secretKey, "POST", {
        account_id: target, display_name: name, enabled: body.active,
      });
      return response({});
    }
    throw new RequestError("Операция недоступна", 400);
  } catch (error) {
    if (error instanceof RequestError) return response({ error: error.message }, error.status);
    if (error instanceof SyntaxError) return response({ error: "Некорректный запрос" }, 400);
    console.error("Diary administrator action failed", error instanceof Error ? error.name : "unknown");
    return response({ error: "Не удалось выполнить операцию" }, 500);
  }
});

export {};
