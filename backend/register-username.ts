// Source for the deployed Supabase Edge Function: register-username
// Deploy target: supabase/functions/register-username/index.ts
import "jsr:@supabase/functions-js/edge-runtime.d.ts";
import { createClient } from "npm:@supabase/supabase-js@2.91.0";
const cors = { "Access-Control-Allow-Origin": "*", "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type", "Access-Control-Allow-Methods": "POST, OPTIONS", "Content-Type": "application/json" };
const reply = (status: number, body: Record<string, unknown>) => new Response(JSON.stringify(body), { status, headers: cors });
async function hash(value: string) { const bytes = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value)); return Array.from(new Uint8Array(bytes)).map(x => x.toString(16).padStart(2, "0")).join(""); }
Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (req.method !== "POST") return reply(405, { error: "Method not allowed" });
  try {
    const body = await req.json();
    const username = String(body.username ?? "").trim().toLowerCase();
    const password = String(body.password ?? "");
    if (!/^[a-z0-9][a-z0-9_.-]{2,23}$/.test(username)) return reply(400, { error: "نام کاربری نامعتبر است." });
    if (password.length < 12 || password.length > 128) return reply(400, { error: "رمز باید ۱۲ تا ۱۲۸ نویسه باشد." });
    const ip = req.headers.get("cf-connecting-ip") ?? req.headers.get("x-forwarded-for")?.split(",")[0]?.trim() ?? "unknown";
    const ipHash = await hash(ip + Deno.env.get("SUPABASE_URL"));
    const admin = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, { auth: { autoRefreshToken: false, persistSession: false } });
    const { data: rate } = await admin.from("signup_rate_limits").select("window_started_at,attempts").eq("ip_hash", ipHash).maybeSingle();
    const now = Date.now(); const started = rate?.window_started_at ? new Date(rate.window_started_at).getTime() : 0;
    if (rate && now - started < 3600000 && rate.attempts >= 5) return reply(429, { error: "تعداد تلاش‌های ساخت حساب زیاد است." });
    await admin.from("signup_rate_limits").upsert({ ip_hash: ipHash, window_started_at: rate && now - started < 3600000 ? rate.window_started_at : new Date().toISOString(), attempts: rate && now - started < 3600000 ? rate.attempts + 1 : 1 }, { onConflict: "ip_hash" });
    const { error } = await admin.auth.admin.createUser({ email: username + "@accounts.ramznegary.app", password, email_confirm: true, user_metadata: { username } });
    if (error) return reply(409, { error: "نام کاربری قبلاً گرفته شده یا ساخت حساب ممکن نیست." });
    return reply(201, { ok: true, username });
  } catch { return reply(400, { error: "درخواست نامعتبر بود." }); }
});