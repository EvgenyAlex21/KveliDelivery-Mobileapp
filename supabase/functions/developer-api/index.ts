const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type, x-admin-token",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

const GROUP_ID = Deno.env.get("GROUP_ID") ?? "00000000-0000-4000-8000-000000000001";
const SUPABASE_URL = Deno.env.get("SUPABASE_URL") ?? "";
const SERVICE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";

function json(data: unknown, status = 200) {
  return new Response(JSON.stringify(data), { status, headers: { ...corsHeaders, "Content-Type": "application/json" } });
}
function constantTimeEqual(a: string, b: string): boolean {
  const left = new TextEncoder().encode(a);
  const right = new TextEncoder().encode(b);
  let diff = left.length ^ right.length;
  for (let i = 0; i < Math.max(left.length, right.length); i++) diff |= (left[i] ?? 0) ^ (right[i] ?? 0);
  return diff === 0;
}
async function sha256(value: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value));
  return [...new Uint8Array(digest)].map((b) => b.toString(16).padStart(2, "0")).join("");
}
function randomToken(bytes = 32): string {
  const data = crypto.getRandomValues(new Uint8Array(bytes));
  return btoa(String.fromCharCode(...data)).replaceAll("+", "-").replaceAll("/", "_").replaceAll("=", "");
}
async function rest(path: string, method = "GET", body?: unknown, prefer = "return=representation"): Promise<any> {
  const response = await fetch(`${SUPABASE_URL}/rest/v1/${path}`, {
    method,
    headers: { apikey: SERVICE_KEY, Authorization: `Bearer ${SERVICE_KEY}`, "Content-Type": "application/json", Prefer: prefer },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  const parsed = text ? (() => { try { return JSON.parse(text); } catch { return text; } })() : null;
  if (!response.ok) throw new Error(typeof parsed === "string" ? parsed : (parsed?.message ?? `Database request failed (${response.status})`));
  return parsed;
}
async function rpc(name: string, args: Record<string, unknown>) { return await rest(`rpc/${name}`, "POST", args); }
async function audit(action: string, target: string | null, details: unknown = {}) {
  await rest("admin_audit", "POST", { group_id: GROUP_ID, action, target, details });
}

Deno.serve(async (request) => {
  if (request.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });
  if (request.method !== "POST") return json({ ok: false, error: "Method not allowed" }, 405);
  if (!SUPABASE_URL || !SERVICE_KEY) return json({ ok: false, error: "Server is not configured" }, 503);
  try {
    const body = await request.json();
    const action = String(body.action ?? "");
    const p = body.parameters && typeof body.parameters === "object" ? body.parameters : body;

    if (action === "login") {
      const expectedLogin = Deno.env.get("DEVELOPER_LOGIN") ?? "";
      const expectedPassword = Deno.env.get("DEVELOPER_PASSWORD") ?? "";
      const login = String(body.login ?? "");
      const password = String(body.password ?? "");
      const deviceId = String(body.device_id ?? "").trim();
      if (expectedLogin.length < 3 || expectedPassword.length < 12) return json({ ok: false, error: "Учетные данные разработчика не настроены на сервере" }, 503);
      if (!deviceId || deviceId.length > 80) return json({ ok: false, error: "Не удалось определить устройство для защиты режима разработчика" }, 400);
      const sourceIp = request.headers.get("cf-connecting-ip") ?? request.headers.get("x-forwarded-for")?.split(",")[0] ?? "unknown";
      const ipHash = await sha256(sourceIp.trim() || "unknown");
      const mayAttempt = await rpc("allow_admin_login", { p_ip_hash: ipHash });
      if (mayAttempt !== true) return json({ ok: false, error: "Слишком много попыток. Повторите вход через 15 минут." }, 429);
      if (!constantTimeEqual(login, expectedLogin) || !constantTimeEqual(password, expectedPassword)) {
        return json({ ok: false, error: "Неверный логин или пароль" }, 401);
      }
      await rpc("reset_admin_login_throttle", { p_ip_hash: ipHash });
      const token = randomToken(32);
      const configuredTtl = Number(Deno.env.get("DEVELOPER_TOKEN_TTL_HOURS") ?? "8");
      const ttlHours = Number.isFinite(configuredTtl) ? Math.max(1, Math.min(configuredTtl, 24)) : 8;
      await rest(
        "developer_device_registry?on_conflict=device_id",
        "POST",
        { device_id: deviceId, last_authenticated_at: new Date().toISOString() },
        "resolution=merge-duplicates,return=minimal",
      );
      await rpc("admin_create_exclusive_session", {
        p_token_hash: await sha256(token),
        p_device_id: deviceId,
        p_expires_at: new Date(Date.now() + ttlHours * 60 * 60 * 1000).toISOString(),
      });
      await audit("developer_login", null, { login, device_id: deviceId }).catch(() => undefined);
      return json({ ok: true, admin_token: token });
    }

    const rawToken = request.headers.get("x-admin-token") ?? "";
    if (!rawToken) return json({ ok: false, error: "Требуется вход разработчика" }, 401);
    const tokenHash = await sha256(rawToken);
    const sessions = await rest(`admin_sessions?token_hash=eq.${encodeURIComponent(tokenHash)}&revoked_at=is.null&expires_at=gt.${encodeURIComponent(new Date().toISOString())}&select=token_hash,device_id`);
    if (!Array.isArray(sessions) || sessions.length === 0 || !sessions[0]?.device_id) return json({ ok: false, error: "Сессия разработчика истекла. Выполните вход повторно." }, 401);
    const sessionDeviceId = String(sessions[0].device_id);

    if (action === "session_ping") {
      return json({ ok: true });
    }

    if (action === "enroll_device") {
      const deviceId = String(body.device_id ?? "").trim();
      const displayName = String(body.display_name ?? "").trim();
      const deviceModel = String(body.device_model ?? "Android").trim().slice(0, 120) || "Android";
      const deviceToken = String(body.device_token ?? "");
      if (!deviceId || deviceId.length > 80 || displayName.length < 2 || displayName.length > 60 || deviceToken.length < 40 || deviceToken.length > 100) {
        return json({ ok: false, error: "Некорректные данные устройства" }, 400);
      }
      await rest(
        "devices?on_conflict=device_id",
        "POST",
        {
          device_id: deviceId,
          group_id: GROUP_ID,
          display_name: displayName,
          device_model: deviceModel,
          token_hash: await sha256(deviceToken),
          active: true,
          last_seen_at: new Date().toISOString(),
          disabled_at: null,
        },
        "resolution=merge-duplicates,return=representation",
      );
      await audit("developer_device_enrolled", deviceId, { display_name: displayName });
      return json({ ok: true, device_token: deviceToken, group_id: GROUP_ID });
    }

    if (action === "impersonation_pull") {
      const settingsRows = await rest(`group_settings?group_id=eq.${GROUP_ID}&select=shared_board_enabled`);
      const sharedBoardEnabled = Array.isArray(settingsRows) && settingsRows.length > 0
        ? settingsRows[0].shared_board_enabled !== false
        : true;
      if (!sharedBoardEnabled) return json({ ok: false, error: "Инвиз доступен только при включенном общем списке" }, 409);
      await rpc("maintain_delivery_board", { p_group_id: GROUP_ID });
      const rows = await rest(`shared_documents?group_id=eq.${GROUP_ID}&document_key=eq.delivery_board&select=payload,revision,updated_at`);
      const document = Array.isArray(rows) ? rows[0] : null;
      if (!document) return json({ ok: false, error: "Общий список еще не создан" }, 404);
      return json({ ok: true, document: { payload: document.payload, revision: document.revision, updated_at: document.updated_at } });
    }

    if (action === "impersonation_push") {
      const settingsRows = await rest(`group_settings?group_id=eq.${GROUP_ID}&select=shared_board_enabled`);
      const sharedBoardEnabled = Array.isArray(settingsRows) && settingsRows.length > 0
        ? settingsRows[0].shared_board_enabled !== false
        : true;
      if (!sharedBoardEnabled) return json({ ok: false, error: "Инвиз доступен только при включенном общем списке" }, 409);
      const payload = p.payload;
      if (!payload || typeof payload !== "object") return json({ ok: false, error: "Некорректный документ общего списка" }, 400);
      const result = await rpc("developer_merge_delivery_board", { p_group_id: GROUP_ID, p_payload: payload });
      await audit("developer_invisible_board_update", null, { revision: result?.revision ?? null });
      return json({ ok: true, ...(result ?? {}) });
    }

    if (action === "impersonation_replace_list") {
      const driverNumber = Number(p.driver_number);
      const sourcePayload = p.payload;
      const boardPayload = p.board_payload;
      const contentHash = String(p.content_hash ?? "");
      const expectedPreviousHash = String(p.expected_previous_hash ?? "");
      if (![1, 2, 3].includes(driverNumber) || !sourcePayload || !boardPayload ||
          contentHash.length < 16 || expectedPreviousHash.length < 16) {
        return json({ ok: false, error: "Некорректные данные для исправления исходного списка" }, 400);
      }
      const result = await rpc("developer_replace_delivery_list", {
        p_group_id: GROUP_ID,
        p_device_id: sessionDeviceId,
        p_admin_token_hash: tokenHash,
        p_driver_number: driverNumber,
        p_payload: sourcePayload,
        p_content_hash: contentHash,
        p_expected_previous_hash: expectedPreviousHash,
        p_board_payload: boardPayload,
      });
      await audit("developer_invisible_source_replaced", String(driverNumber), {
        status: result?.status ?? null,
        revision: result?.board_revision ?? null,
      });
      return json({ ok: true, ...(result ?? {}) });
    }

    if (action === "shared_data_pull") {
      const rows = await rest(
        `shared_documents?group_id=eq.${encodeURIComponent(GROUP_ID)}&document_key=in.(employees,stats)&select=document_key,payload,revision`,
      );
      return json({ ok: true, documents: Array.isArray(rows) ? rows : [] });
    }

    if (action === "shared_data_push") {
      if (!Array.isArray(p.employees) || !Array.isArray(p.stats)) {
        return json({ ok: false, error: "Некорректные данные общей базы и статистики" }, 400);
      }
      const result = await rpc("developer_sync_shared_documents", {
        p_group_id: GROUP_ID,
        p_device_id: sessionDeviceId,
        p_admin_token_hash: tokenHash,
        p_employees: p.employees,
        p_stats: p.stats,
      });
      return json({ ok: true, ...(result ?? {}) });
    }

    if (action === "overview") {
      await rpc("expire_driver_leases", { p_group_id: GROUP_ID });
      await rpc("maintain_delivery_board", { p_group_id: GROUP_ID });
      const settingsRows = await rest(`group_settings?group_id=eq.${GROUP_ID}&select=shared_board_enabled`);
      const sharedBoardEnabled = Array.isArray(settingsRows) && settingsRows.length > 0
        ? settingsRows[0].shared_board_enabled !== false
        : true;
      const leases = await rest(`driver_leases?group_id=eq.${GROUP_ID}&select=driver_number,device_id,active,lease_until`);
      const devices = await rest(`devices?group_id=eq.${GROUP_ID}&select=device_id,display_name,device_model,active,last_seen_at,created_at&order=created_at.asc`);
      const developerDevices = await rest("developer_device_registry?select=device_id");
      const developerDeviceIds = new Set((developerDevices ?? []).map((device: any) => String(device.device_id)));
      const markedDevices = (devices ?? []).map((device: any) => ({
        ...device,
        is_developer: developerDeviceIds.has(String(device.device_id)),
        is_current_developer: String(device.device_id) === sessionDeviceId,
      }));
      const auditEvents = await rest(`admin_audit?group_id=eq.${GROUP_ID}&select=id,action,target,details,created_at&order=created_at.desc&limit=20`);
      const byId = new Map(markedDevices.map((d: any) => [d.device_id, d]));
      const slots = [1, 2, 3].map((number) => {
        const lease = (leases ?? []).find((l: any) => l.driver_number === number && l.active);
        const owner = lease ? byId.get(lease.device_id) as any : null;
        return {
          driver_number: number, occupied: !!lease,
          display_name: owner?.display_name ?? null,
          device_model: owner?.device_model ?? null,
          lease_until: lease?.lease_until ?? null,
        };
      });
      return json({ ok: true, slots, devices: markedDevices, audit: auditEvents ?? [], shared_board_enabled: sharedBoardEnabled });
    }

    if (action === "set_shared_board_enabled") {
      const enabled = p.enabled !== false;
      await rpc("admin_set_shared_board_enabled", { p_group_id: GROUP_ID, p_enabled: enabled });
      await audit("set_shared_board_enabled", null, { enabled });
      return json({
        ok: true,
        shared_board_enabled: enabled,
        message: enabled
          ? "Общий список включен для всех устройств"
          : "Общий список выключен. Каждое устройство ведет локальный список.",
      });
    }

    if (action === "force_release") {
      const driver = Number(p.driver_number);
      if (![1, 2, 3].includes(driver)) return json({ ok: false, error: "Некорректный водитель" }, 400);
      await rpc("admin_force_release_driver", {
        p_group_id: GROUP_ID,
        p_driver_number: driver,
      });
      await audit("force_release_driver", String(driver));
      return json({ ok: true, message: `Сессия водителя №${driver} принудительно завершена` });
    }

    if (action === "disable_device" || action === "enable_device") {
      const deviceId = String(p.device_id ?? "");
      if (!deviceId) return json({ ok: false, error: "Не указано устройство" }, 400);
      const active = action === "enable_device";
      if (!active && deviceId === sessionDeviceId) {
        return json({ ok: false, error: "Нельзя отключить устройство, на котором сейчас открыт режим разработчика." }, 409);
      }
      await rpc("admin_set_device_active", {
        p_group_id: GROUP_ID,
        p_device_id: deviceId,
        p_active: active,
      });
      await audit(action, deviceId);
      return json({ ok: true, message: active ? "Устройство допущено" : "Устройство отключено от группы" });
    }

    if (action === "delete_device") {
      const deviceId = String(p.device_id ?? "").trim();
      if (!deviceId) return json({ ok: false, error: "Не указано устройство" }, 400);
      const protectedRows = await rest(`developer_device_registry?device_id=eq.${encodeURIComponent(deviceId)}&select=device_id`);
      const isDeveloperDevice = deviceId === sessionDeviceId || (Array.isArray(protectedRows) && protectedRows.length > 0);
      if (isDeveloperDevice) {
        const expectedPassword = Deno.env.get("DEVELOPER_PASSWORD") ?? "";
        const suppliedPassword = String(p.developer_password ?? "");
        if (!expectedPassword || !constantTimeEqual(suppliedPassword, expectedPassword)) {
          return json({ ok: false, error: "Для удаления устройства разработчика требуется правильный пароль разработчика." }, 401);
        }
      }
      await rpc("admin_delete_device", { p_group_id: GROUP_ID, p_device_id: deviceId });
      if (deviceId === sessionDeviceId) {
        await rest(`admin_sessions?device_id=eq.${encodeURIComponent(deviceId)}&revoked_at=is.null`, "PATCH", { revoked_at: new Date().toISOString() });
      }
      await audit("delete_device", deviceId);
      return json({ ok: true, message: "Устройство и его регистрация полностью удалены. Для повторного подключения нужен новый код." });
    }

    if (action === "clear_delivery_board") {
      const result = await rpc("admin_clear_delivery_board", { p_group_id: GROUP_ID });
      const revision = Number(result?.revision ?? 0);
      await audit("clear_delivery_board", null, { revision, business_day: result?.business_day ?? null });
      return json({
        ok: true,
        revision,
        business_day: result?.business_day ?? null,
        message: "Общий список текущего рабочего дня очищен. Рабочие места и устройства сохранены.",
      });
    }

    if (action === "reset_all_sessions") {
      await rpc("admin_reset_driver_sessions", { p_group_id: GROUP_ID });
      await audit("reset_all_sessions", null);
      return json({ ok: true, message: "Все водительские сессии завершены" });
    }

    if (action === "clear_employee_database" || action === "clear_shared_statistics") {
      const documentKey = action === "clear_employee_database" ? "employees" : "stats";
      const result = await rpc("admin_clear_shared_data", {
        p_group_id: GROUP_ID,
        p_document_key: documentKey,
      });
      await audit(action, null, { reset_at: result?.reset_at ?? null, revision: result?.revision ?? null });
      return json({
        ok: true,
        reset_at: Number(result?.reset_at ?? 0),
        revision: Number(result?.revision ?? 0),
        message: action === "clear_employee_database"
          ? "Общая база сотрудников очищена. Устройства удалят старые записи при синхронизации."
          : "Общая статистика очищена. Локальная статистика устройств сохранена.",
      });
    }

    if (action === "create_invite") {
      const code = randomToken(9).replaceAll("-", "A").replaceAll("_", "B").slice(0, 12).toUpperCase();
      const expiresAt = new Date(Date.now() + 24 * 60 * 60 * 1000).toISOString();
      await rest("enrollment_codes", "POST", {
        group_id: GROUP_ID, code_hash: await sha256(code),
        expires_at: expiresAt, created_by: "developer",
      });
      await audit("create_enrollment_code", null, { expires_at: expiresAt });
      return json({ ok: true, invite_code: code, expires_at: expiresAt });
    }

    if (action === "logout") {
      await rest(`admin_sessions?token_hash=eq.${encodeURIComponent(tokenHash)}`, "PATCH", { revoked_at: new Date().toISOString() });
      return json({ ok: true });
    }

    return json({ ok: false, error: "Неизвестная операция" }, 400);
  } catch (error) {
    console.error("developer-api error", error);
    return json({ ok: false, error: error instanceof Error ? error.message : "Внутренняя ошибка сервера" }, 500);
  }
});
