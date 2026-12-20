const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type, x-device-token",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

const GROUP_ID = Deno.env.get("GROUP_ID") ?? "00000000-0000-4000-8000-000000000001";
const SUPABASE_URL = Deno.env.get("SUPABASE_URL") ?? "";
const SERVICE_KEY = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";

function json(data: unknown, status = 200) {
  return new Response(JSON.stringify(data), {
    status,
    headers: { ...corsHeaders, "Content-Type": "application/json" },
  });
}

function constantTimeEqual(a: string, b: string): boolean {
  const left = new TextEncoder().encode(a);
  const right = new TextEncoder().encode(b);
  let diff = left.length ^ right.length;
  const max = Math.max(left.length, right.length);
  for (let i = 0; i < max; i++) diff |= (left[i] ?? 0) ^ (right[i] ?? 0);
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

async function rest(path: string, method = "GET", body?: unknown): Promise<any> {
  const response = await fetch(`${SUPABASE_URL}/rest/v1/${path}`, {
    method,
    headers: {
      "apikey": SERVICE_KEY,
      "Authorization": `Bearer ${SERVICE_KEY}`,
      "Content-Type": "application/json",
      "Prefer": "return=representation",
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const text = await response.text();
  const parsed = text ? (() => { try { return JSON.parse(text); } catch { return text; } })() : null;
  if (!response.ok) throw new Error(typeof parsed === "string" ? parsed : (parsed?.message ?? `Database request failed (${response.status})`));
  return parsed;
}

async function rpc(name: string, args: Record<string, unknown>) {
  return await rest(`rpc/${name}`, "POST", args);
}

async function authenticateDevice(request: Request) {
  const rawToken = request.headers.get("x-device-token") ?? "";
  if (!rawToken) return null;
  const tokenHash = await sha256(rawToken);
  const rows = await rest(`devices?token_hash=eq.${encodeURIComponent(tokenHash)}&group_id=eq.${GROUP_ID}&select=device_id,group_id,display_name,device_model,active`);
  const device = Array.isArray(rows) ? rows[0] : null;
  if (device?.active) {
    await rest(`devices?device_id=eq.${encodeURIComponent(device.device_id)}`, "PATCH", { last_seen_at: new Date().toISOString() });
  }
  return device;
}

Deno.serve(async (request) => {
  if (request.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });
  if (request.method !== "POST") return json({ ok: false, error: "Method not allowed" }, 405);
  if (!SUPABASE_URL || !SERVICE_KEY) return json({ ok: false, error: "Server is not configured" }, 503);

  try {
    const body = await request.json();
    const action = String(body.action ?? "");
    const p = body.parameters && typeof body.parameters === "object" ? body.parameters : body;

    if (action === "enroll") {
      const displayName = String(body.display_name ?? "").trim();
      const deviceId = String(body.device_id ?? "").trim();
      const deviceModel = String(body.device_model ?? "Android").trim().slice(0, 120);
      const pairingCode = String(body.pairing_code ?? "");
      if (displayName.length < 2 || displayName.length > 20 || !deviceId || deviceId.length > 80 || pairingCode.length < 8) {
        return json({ ok: false, error: "Проверьте имя и код приглашения" }, 400);
      }
      const bootstrapCode = Deno.env.get("INITIAL_PAIRING_CODE") ?? "";
      const bootstrapAllowed = bootstrapCode.length >= 8 && constantTimeEqual(pairingCode, bootstrapCode);
      const deviceToken = String(body.device_token ?? "");
      if (deviceToken.length < 40 || deviceToken.length > 100) return json({ ok: false, error: "Некорректный токен устройства" }, 400);
      const tokenHash = await sha256(deviceToken);
      const registered = await rpc("register_device_with_code", {
        p_group_id: GROUP_ID,
        p_device_id: deviceId,
        p_display_name: displayName,
        p_device_model: deviceModel,
        p_token_hash: tokenHash,
        p_code_hash: await sha256(pairingCode),
        p_is_bootstrap: bootstrapAllowed,
      });
      if (registered !== true) return json({ ok: false, error: "Код приглашения неверный или использован. Обратитесь к разработчику." }, 403);
      return json({ ok: true, device_token: deviceToken, group_id: GROUP_ID });
    }

    const device = await authenticateDevice(request);
    if (!device) return json({ ok: false, error: "Устройство не авторизовано. Повторите подключение или обратитесь к разработчику." }, 401);
    if (!device.active) return json({ ok: false, error: "Доступ к команде временно отключен разработчиком." }, 403);

    if (action === "rename_device") {
      const displayName = String(p.display_name ?? "").trim();
      if (displayName.length < 2 || displayName.length > 20 || displayName.toLowerCase() === "x_evgenyalex_x") {
        return json({ ok: false, error: "Укажите имя с длиной 2-20 символов" }, 400);
      }
      await rest(
        `devices?device_id=eq.${encodeURIComponent(device.device_id)}&group_id=eq.${encodeURIComponent(GROUP_ID)}&active=eq.true`,
        "PATCH",
        { display_name: displayName, last_seen_at: new Date().toISOString() },
      );
      return json({ ok: true, display_name: displayName });
    }

    if (action === "settings") {
      await rpc("maintain_delivery_board", { p_group_id: GROUP_ID });
      const rows = await rest(`group_settings?group_id=eq.${GROUP_ID}&select=shared_board_enabled`);
      const sharedBoardEnabled = Array.isArray(rows) && rows.length > 0
        ? rows[0].shared_board_enabled !== false
        : true;
      return json({ ok: true, shared_board_enabled: sharedBoardEnabled });
    }

    if (action === "stats_pull") {
      const rows = await rest(
        `shared_documents?group_id=eq.${encodeURIComponent(GROUP_ID)}&document_key=eq.stats&select=payload,revision&limit=1`,
      );
      const row = Array.isArray(rows) ? rows[0] : null;
      return json({ ok: true, payload: row?.payload ?? [], revision: row?.revision ?? 0 });
    }

    if (action === "employees_pull") {
      const rows = await rest(
        `shared_documents?group_id=eq.${encodeURIComponent(GROUP_ID)}&document_key=eq.employees&select=payload,revision&limit=1`,
      );
      const row = Array.isArray(rows) ? rows[0] : null;
      return json({ ok: true, payload: row?.payload ?? [], revision: row?.revision ?? 0 });
    }

    if (action === "employees_push") {
      if (!Array.isArray(p.payload)) return json({ ok: false, error: "База сотрудников должна быть массивом" }, 400);
      const result = await rpc("sync_merge_employees_for_device", {
        p_group_id: GROUP_ID,
        p_device_id: device.device_id,
        p_payload: p.payload,
      });
      return json({ ok: true, revision: result?.revision ?? 0, payload: result?.payload ?? [] });
    }

    if (action === "slots") {
      await rpc("expire_driver_leases", { p_group_id: GROUP_ID });
      await rpc("maintain_delivery_board", { p_group_id: GROUP_ID });
      const rows = await rest(`driver_leases?group_id=eq.${GROUP_ID}&select=driver_number,device_id,active,lease_until`);
      const devices = await rest(`devices?group_id=eq.${GROUP_ID}&select=device_id,display_name,device_model,active`);
      const byId = new Map((devices ?? []).map((item: any) => [item.device_id, item]));
      const slots = [1, 2, 3].map((number) => {
        const lease = (rows ?? []).find((item: any) => item.driver_number === number && item.active);
        const owner = lease ? byId.get(lease.device_id) as any : null;
        return {
          driver_number: number,
          occupied: !!lease,
          display_name: owner?.display_name ?? null,
          device_model: owner?.device_model ?? null,
          lease_until: lease?.lease_until ?? null,
          is_mine: lease?.device_id === device.device_id,
        };
      });
      return json({ ok: true, slots });
    }

    if (action === "claim") {
      const driverNumber = Number(p.driver_number);
      const leaseToken = randomToken(32);
      const result = await rpc("claim_driver", {
        p_group_id: GROUP_ID,
        p_driver_number: driverNumber,
        p_device_id: device.device_id,
        p_lease_token_hash: await sha256(leaseToken),
        p_lease_seconds: 43200,
      });
      if (!result?.ok) return json({ ok: false, ...result });
      return json({ ok: true, lease_token: leaseToken, lease_until: result.lease_until });
    }

    if (action === "heartbeat") {
      const result = await rpc("heartbeat_driver", {
        p_group_id: GROUP_ID,
        p_driver_number: Number(p.driver_number),
        p_device_id: device.device_id,
        p_lease_token_hash: await sha256(String(p.lease_token ?? "")),
        p_lease_seconds: 43200,
      });
      return json({ ok: result === true });
    }

    if (action === "finish") {
      const driverNumber = Number(p.driver_number);
      if (![1, 2, 3].includes(driverNumber)) return json({ ok: false, error: "Некорректный водитель" }, 400);
      const finished = await rpc("finish_driver_trip", {
        p_group_id: GROUP_ID,
        p_driver_number: driverNumber,
        p_device_id: device.device_id,
        p_lease_token_hash: await sha256(String(p.lease_token ?? "")),
      });
      return json({ ok: true, finished: finished === true });
    }

    if (action === "release") {
      const result = await rpc("release_driver", {
        p_group_id: GROUP_ID,
        p_driver_number: Number(p.driver_number),
        p_device_id: device.device_id,
        p_lease_token_hash: await sha256(String(p.lease_token ?? "")),
      });
      return json({ ok: true, released: result === true });
    }

    if (action === "sync_pull") {
      const leaseToken = String(p.lease_token ?? "");
      if (leaseToken.length < 40) return json({ ok: false, error: "Нет действующего рабочего места для синхронизации" }, 403);
      const documents = await rpc("sync_pull_documents", {
        p_group_id: GROUP_ID,
        p_device_id: device.device_id,
        p_lease_token_hash: await sha256(leaseToken),
      });
      return json({ ok: true, documents: Array.isArray(documents) ? documents : [] });
    }

    if (action === "sync_board_pull") {
      const leaseToken = String(p.lease_token ?? "");
      if (leaseToken.length < 40) return json({ ok: false, error: "Нет действующего рабочего места для синхронизации" }, 403);
      const documents = await rpc("sync_pull_delivery_board", {
        p_group_id: GROUP_ID,
        p_device_id: device.device_id,
        p_lease_token_hash: await sha256(leaseToken),
      });
      return json({ ok: true, documents: Array.isArray(documents) ? documents : [] });
    }

    if (action === "sync_push") {
      const key = String(p.document_key ?? "");
      const allowed = ["employees", "stats", "stats_shared_v2", "trip:1", "trip:2", "trip:3"];
      if (!allowed.includes(key)) return json({ ok: false, error: "Недопустимый тип синхронизируемых данных" }, 400);
      const leaseToken = String(p.lease_token ?? "");
      if (leaseToken.length < 40) return json({ ok: false, error: "Нет действующего рабочего места для синхронизации" }, 403);
      let payload = p.payload;
      if (key === "stats" || key === "stats_shared_v2") {
        if (!Array.isArray(payload)) return json({ ok: false, error: `${key} должен быть массивом` }, 400);
        payload = payload.filter((item: any) => item && typeof item === "object" && item.sharedBoardRecord === true);
      }
      const result = await rpc("sync_merge_document", {
        p_group_id: GROUP_ID,
        p_document_key: key,
        p_payload: payload,
        p_expected_revision: p.expected_revision === undefined ? null : Number(p.expected_revision),
        p_device_id: device.device_id,
        p_lease_token_hash: await sha256(leaseToken),
      });
      return json({ ok: true, ...result });
    }

    if (action === "sync_board_push") {
      const leaseToken = String(p.lease_token ?? "");
      if (leaseToken.length < 40) return json({ ok: false, error: "Нет действующего рабочего места для синхронизации" }, 403);
      const result = await rpc("sync_merge_delivery_board", {
        p_group_id: GROUP_ID,
        p_payload: p.payload,
        p_device_id: device.device_id,
        p_lease_token_hash: await sha256(leaseToken),
      });
      return json({ ok: true, ...result });
    }

    if (action === "sync_delete") {
      const key = String(p.document_key ?? "");
      if (!/^trip:[123]$/.test(key)) return json({ ok: false, error: "Удалять можно только документ списка" }, 400);
      const leaseToken = String(p.lease_token ?? "");
      if (leaseToken.length < 40) return json({ ok: false, error: "Нет действующего рабочего места для синхронизации" }, 403);
      const deleted = await rpc("sync_delete_trip_document", {
        p_group_id: GROUP_ID,
        p_driver_number: Number(key.split(":")[1]),
        p_device_id: device.device_id,
        p_lease_token_hash: await sha256(leaseToken),
      });
      return json({ ok: true, deleted: deleted === true });
    }

    if (action === "submit_list") {
      const leaseToken = String(p.lease_token ?? "");
      const driverNumber = Number(p.driver_number);
      const payload = p.payload;
      const boardPayload = p.board_payload;
      const contentHash = String(p.content_hash ?? "");
      if (leaseToken.length < 40 || ![1, 2, 3].includes(driverNumber) ||
          !payload || !boardPayload || contentHash.length < 16) {
        return json({ ok: false, error: "Некорректные данные исходного списка" }, 400);
      }
      const result = await rpc("submit_delivery_list", {
        p_group_id: GROUP_ID, p_device_id: device.device_id,
        p_lease_token_hash: await sha256(leaseToken), p_driver_number: driverNumber,
        p_payload: payload, p_content_hash: contentHash, p_board_payload: boardPayload,
      });
      return json({ ok: true, ...(result ?? {}) });
    }

    if (action === "replace_list") {
      const leaseToken = String(p.lease_token ?? "");
      const driverNumber = Number(p.driver_number);
      const sourcePayload = p.payload;
      const boardPayload = p.board_payload;
      const contentHash = String(p.content_hash ?? "");
      const expectedPreviousHash = String(p.expected_previous_hash ?? "");
      if (leaseToken.length < 40 || ![1, 2, 3].includes(driverNumber) ||
          !sourcePayload || !boardPayload || contentHash.length < 16 || expectedPreviousHash.length < 16) {
        return json({ ok: false, error: "Некорректные данные для исправления списка или устаревшая версия" }, 400);
      }
      const result = await rpc("replace_delivery_list", {
        p_group_id: GROUP_ID,
        p_device_id: device.device_id,
        p_lease_token_hash: await sha256(leaseToken),
        p_driver_number: driverNumber,
        p_payload: sourcePayload,
        p_content_hash: contentHash,
        p_expected_previous_hash: expectedPreviousHash,
        p_board_payload: boardPayload,
      });
      return json({ ok: true, ...(result ?? {}) });
    }

    if (action === "list_submissions") {
      const leaseToken = String(p.lease_token ?? "");
      if (leaseToken.length < 40) return json({ ok: false, error: "Нет действующего рабочего места" }, 403);
      const submissions = await rpc("pull_delivery_list_submissions", {
        p_group_id: GROUP_ID, p_device_id: device.device_id,
        p_lease_token_hash: await sha256(leaseToken),
      });
      return json({ ok: true, submissions: Array.isArray(submissions) ? submissions : [] });
    }

    if (action === "location_start") {
      const leaseToken = String(p.lease_token ?? "");
      const driverNumber = Number(p.driver_number);
      if (leaseToken.length < 40 || ![1, 2, 3].includes(driverNumber)) {
        return json({ ok: false, error: "Нет действующего водительского места" }, 403);
      }
      const enabled = await rpc("set_driver_location_sharing", {
        p_group_id: GROUP_ID,
        p_device_id: device.device_id,
        p_driver_number: driverNumber,
        p_lease_token_hash: await sha256(leaseToken),
        p_enabled: true,
      });
      if (enabled !== true) return json({ ok: false, error: "Не удалось включить передачу геопозиции" }, 409);
      return json({ ok: true, enabled: true });
    }

    if (action === "location_stop") {
      await rpc("set_driver_location_sharing", {
        p_group_id: GROUP_ID,
        p_device_id: device.device_id,
        p_driver_number: null,
        p_lease_token_hash: null,
        p_enabled: false,
      });
      return json({ ok: true, enabled: false });
    }

    if (action === "location_update") {
      const leaseToken = String(p.lease_token ?? "");
      const driverNumber = Number(p.driver_number);
      const latitude = Number(p.latitude), longitude = Number(p.longitude);
      if (leaseToken.length < 40 || ![1, 2, 3].includes(driverNumber) || !Number.isFinite(latitude) || !Number.isFinite(longitude) || Math.abs(latitude) > 90 || Math.abs(longitude) > 180) {
        return json({ ok: false, error: "Некорректные координаты" }, 400);
      }
      await rpc("upsert_driver_location", {
        p_group_id: GROUP_ID, p_device_id: device.device_id,
        p_lease_token_hash: await sha256(leaseToken), p_driver_number: driverNumber,
        p_latitude: latitude, p_longitude: longitude,
        p_accuracy_m: p.accuracy_m == null ? null : Number(p.accuracy_m),
        p_bearing: p.bearing == null ? null : Number(p.bearing),
        p_speed_mps: p.speed_mps == null ? null : Number(p.speed_mps),
      });
      return json({ ok: true });
    }

    if (action === "locations_pull") {
      const locations = await rpc("pull_driver_locations", {
        p_group_id: GROUP_ID,
        p_device_id: device.device_id,
        p_lease_token_hash: null,
      });
      return json({ ok: true, locations: Array.isArray(locations) ? locations : [] });
    }

    return json({ ok: false, error: "Неизвестная операция" }, 400);
  } catch (error) {
    console.error("driver-api error", error);
    return json({ ok: false, error: error instanceof Error ? error.message : "Внутренняя ошибка сервера" }, 500);
  }
});
