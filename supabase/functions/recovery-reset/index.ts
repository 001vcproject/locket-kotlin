// Stage 2 (C-04): Zero-knowledge recovery-key password reset Edge Function.
// Deploy with: supabase functions deploy recovery-reset --project-ref mthlcoisnwacsefgemwv
//
// Security model:
// - Raw recovery keys and DEKs are NEVER sent to or stored by this function.
// - Clients send only the domain-separated PBKDF2 verifier ("locket-recovery-verifier-v1|...")
//   plus the newly client-wrapped password DEK bundle.
// - Both email and IP failures are rate-limited via public.recovery_reset_attempts (service-role only).
// - Verifier comparison uses constant-time equality over SHA-256 digests.

import { createClient } from "https://esm.sh/@supabase/supabase-js@2.45.4";

const WINDOW_MS = 15 * 60 * 1000;
const MAX_EMAIL_FAILURES = 5;
const MAX_IP_FAILURES = 15;

const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Content-Type": "application/json",
};

async function sha256Hex(input: string): Promise<string> {
  const bytes = new TextEncoder().encode(input);
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

async function constantTimeEquals(a: string, b: string): Promise<boolean> {
  const ha = new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(a)));
  const hb = new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(b)));
  let diff = 0;
  for (let i = 0; i < ha.length; i++) diff |= ha[i] ^ hb[i];
  return diff === 0;
}

function json(status: number, payload: Record<string, unknown>): Response {
  return new Response(JSON.stringify(payload), { status, headers: corsHeaders });
}

Deno.serve(async (req) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });
  if (req.method !== "POST") return json(405, { error: "method_not_allowed" });

  const supabaseUrl = Deno.env.get("SUPABASE_URL") ?? "";
  const serviceKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";
  if (!supabaseUrl || !serviceKey) return json(503, { error: "server_not_configured" });

  const admin = createClient(supabaseUrl, serviceKey, {
    auth: { persistSession: false, autoRefreshToken: false },
  });

  let body: Record<string, unknown>;
  try {
    body = await req.json();
  } catch {
    return json(400, { error: "invalid_json" });
  }

  const action = String(body.action ?? "");
  const email = String(body.email ?? "").trim().toLowerCase();
  if (!email.includes("@") || email.length < 5) {
    return json(400, { error: "invalid_email" });
  }

  const emailHash = await sha256Hex(email);
  const ip = req.headers.get("x-forwarded-for")?.split(",")[0]?.trim() ?? "unknown";
  const ipHash = await sha256Hex(ip);
  const since = Date.now() - WINDOW_MS;

  const [{ count: emailFails }, { count: ipFails }] = await Promise.all([
    admin
      .from("recovery_reset_attempts")
      .select("id", { count: "exact", head: true })
      .eq("email_hash", emailHash)
      .eq("succeeded", false)
      .gte("attempted_at", since),
    admin
      .from("recovery_reset_attempts")
      .select("id", { count: "exact", head: true })
      .eq("ip_hash", ipHash)
      .eq("succeeded", false)
      .gte("attempted_at", since),
  ]);

  if ((emailFails ?? 0) >= MAX_EMAIL_FAILURES || (ipFails ?? 0) >= MAX_IP_FAILURES) {
    return json(429, { error: "rate_limited" });
  }

  const { data: profile } = await admin
    .from("profiles")
    .select("id")
    .eq("email", email)
    .maybeSingle();

  if (!profile?.id) {
    await admin.from("recovery_reset_attempts").insert({
      email_hash: emailHash,
      ip_hash: ipHash,
      succeeded: false,
      attempted_at: Date.now(),
    });
    return json(401, { error: "invalid_recovery_key" });
  }

  const { data: wrap } = await admin
    .from("key_wraps")
    .select(
      "account_id, key_version, recovery_wrapped_dek, recovery_kdf_salt, recovery_kdf_iterations, recovery_wrap_iv, recovery_verifier_hash, recovery_verifier_salt, recovery_verifier_iterations",
    )
    .eq("account_id", profile.id)
    .maybeSingle();

  if (!wrap?.recovery_verifier_hash || !wrap?.recovery_verifier_salt || !wrap?.recovery_verifier_iterations) {
    return json(409, { error: "recovery_not_enrolled" });
  }

  if (action === "prepare") {
    return json(200, {
      verifier_salt: wrap.recovery_verifier_salt,
      verifier_iterations: wrap.recovery_verifier_iterations,
      recovery_wrapped_dek: wrap.recovery_wrapped_dek,
      recovery_kdf_salt: wrap.recovery_kdf_salt,
      recovery_kdf_iterations: wrap.recovery_kdf_iterations,
      recovery_wrap_iv: wrap.recovery_wrap_iv,
      key_version: wrap.key_version,
    });
  }

  if (action === "complete") {
    const submittedVerifier = String(body.recovery_verifier ?? "");
    const newPassword = String(body.new_password ?? "");
    const pwWrapped = String(body.password_wrapped_dek ?? "");
    const pwSalt = String(body.password_kdf_salt ?? "");
    const pwIter = Number(body.password_kdf_iterations ?? 0);
    const pwIv = String(body.password_wrap_iv ?? "");
    const expectedVersion = Number(body.expected_key_version ?? 0);

    if (
      !submittedVerifier ||
      newPassword.length < 8 ||
      pwWrapped.length < 40 ||
      pwSalt.length < 16 ||
      pwIter < 10_000 ||
      pwIter > 5_000_000 ||
      !pwIv
    ) {
      return json(400, { error: "invalid_payload" });
    }

    const ok = await constantTimeEquals(submittedVerifier, wrap.recovery_verifier_hash);
    if (!ok) {
      await admin.from("recovery_reset_attempts").insert({
        email_hash: emailHash,
        ip_hash: ipHash,
        succeeded: false,
        attempted_at: Date.now(),
      });
      return json(401, { error: "invalid_recovery_key" });
    }

    if (expectedVersion !== wrap.key_version) {
      return json(409, { error: "stale_key_version" });
    }

    const { error: patchErr } = await admin
      .from("key_wraps")
      .update({
        password_wrapped_dek: pwWrapped,
        password_kdf_salt: pwSalt,
        password_kdf_iterations: pwIter,
        password_wrap_iv: pwIv,
        key_version: wrap.key_version + 1,
        updated_at: Date.now(),
      })
      .eq("account_id", profile.id)
      .eq("key_version", wrap.key_version);

    if (patchErr) return json(500, { error: "key_wrap_update_failed" });

    const { error: authErr } = await admin.auth.admin.updateUserById(profile.id, {
      password: newPassword,
    });

    if (authErr) {
      return json(500, { error: "auth_password_update_failed" });
    }

    await admin.from("recovery_reset_attempts").insert({
      email_hash: emailHash,
      ip_hash: ipHash,
      succeeded: true,
      attempted_at: Date.now(),
    });

    return json(200, { ok: true, key_version: wrap.key_version + 1 });
  }

  return json(400, { error: "unknown_action" });
});
