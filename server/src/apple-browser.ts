// Apple web authorization for Android. The browser only sees a one-use return
// ticket. Redeeming it also requires the nonce held by the originating app.
import { signIn } from "./accounts";
import { AppleBrowserFinish, AppleBrowserStart } from "./api";
import { APPLE_TOKEN_URL, appleClientSecret, appleRevocationConfigured } from "./apple-revoke";
import { HttpError, json, readJson } from "./http";
import { appleConfig, identityDeps, verifyIdentityToken } from "./identity";
import { sha256Hex } from "./jwt";
import type { RouteContext } from "./routes";
import { preferredLanguage } from "./web";
import { randomToken } from "./sessions";

const lifetime = 5 * 60_000;
function config(rc: RouteContext) {
  const { APPLE_SERVICE_ID: clientId, APPLE_RETURN_URL: redirect } = rc.env;
  if (!clientId || !appleRevocationConfigured(rc.env) || rc.url.protocol !== "https:" ||
      redirect !== rc.url.origin + "/auth/apple/return") {
    throw new HttpError("unavailable", "Apple browser sign-in is unavailable.");
  }
  return { clientId, redirect };
}

export async function appleBrowserStart(rc: RouteContext): Promise<Response> {
  const { clientId, redirect } = config(rc);
  const { nonceHash } = await readJson(rc.request, AppleBrowserStart);
  const state = randomToken("");
  await rc.env.DB.prepare(
    "INSERT INTO apple_signin_attempts (state, nonce_hash, expires_at) VALUES (?, ?, ?)",
  ).bind(state, nonceHash, identityDeps.now() + lifetime).run();
  const url = new URL("https://appleid.apple.com/auth/authorize");
  url.search = new URLSearchParams({
    client_id: clientId, redirect_uri: redirect, response_type: "code",
    response_mode: "form_post", state, nonce: nonceHash,
  }).toString();
  return json({ url: url.toString() });
}

const invalid = () => new HttpError("unauthorized", "Sign-in expired or invalid. Please try again.");

export async function appleBrowserReturn(rc: RouteContext): Promise<Response> {
  config(rc);
  const type = rc.request.headers.get("content-type")?.split(";")[0]?.trim().toLowerCase();
  if (type !== "application/x-www-form-urlencoded") throw new HttpError("bad_request", "Expected an Apple form.");
  if (Number(rc.request.headers.get("content-length")) > 8192) throw new HttpError("payload_too_large", "Form too large.");
  const bytes = await rc.request.arrayBuffer();
  if (bytes.byteLength > 8192) throw new HttpError("payload_too_large", "Form too large.");
  const form = new URLSearchParams(new TextDecoder().decode(bytes));
  const state = form.get("state");
  const code = form.get("code");
  const cancelled = form.has("error");
  if (!state || !/^[A-Za-z0-9_-]{43}$/.test(state) || (!cancelled && (!code || code.length > 2048))) {
    throw new HttpError("bad_request", "Invalid Apple response.");
  }
  const ticket = randomToken("");
  const now = identityDeps.now();
  const result = await rc.env.DB.prepare(
    "UPDATE apple_signin_attempts SET ticket_hash=?, code=? WHERE state=? AND ticket_hash IS NULL AND expires_at>?",
  ).bind(await sha256Hex(ticket), cancelled ? null : code, state, now).run();
  if (result.meta.changes !== 1) throw invalid();

  // An explicit gesture permits a browser to open the app. No caller-supplied
  // redirect, raw nonce, authorization code or identity/session token in the URL.
  const pkg = rc.env.ENVIRONMENT === "production" ? "dev.tavtav.android" : "dev.tavtav.android.debug";
  const link = "intent://apple-return?state=" + state + "&amp;ticket=" + ticket +
    "#Intent;scheme=" + pkg + ";package=" + pkg + ";end";
  const lang = preferredLanguage(rc.request.headers.get("accept-language"), ["en", "de", "nl", "el", "fa"] as const);
  const title = {
    en: "Return to Tavtav", de: "Zurück zu Tavtav", nl: "Terug naar Tavtav",
    el: "Επιστροφή στο Tavtav", fa: "بازگشت به Tavtav",
  }[lang];
  return new Response(`<!doctype html>
<html lang="${lang}" dir="${lang === "fa" ? "rtl" : "ltr"}">
<meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>Tavtav</title>
<style>
  body{margin:0;display:grid;place-items:center;min-height:100svh;text-align:center;background:#faf5eb;color:#382213}
  h1{font: bold 2.4rem Georgia,serif;margin:0 0 2rem}
  a{display:inline-block;font:600 1.1rem system-ui;padding:1rem 2rem;background:#754018;color:#fff;border-radius:4rem;text-decoration:none}
  @media(prefers-color-scheme:dark){body{background:#211710;color:#ffedd6}a{background:#ffc782;color:#3b200a}}
</style>
<main><h1>Tavtav</h1><a href="${link}">${title}</a></main></html>`, {
    headers: {
      "content-type": "text/html; charset=utf-8", "content-language": lang, "referrer-policy": "no-referrer",
      "content-security-policy": "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'; base-uri 'none'",
      "x-content-type-options": "nosniff",
    },
  });
}

export async function appleBrowserFinish(rc: RouteContext): Promise<Response> {
  const { clientId, redirect } = config(rc);
  const { state, ticket, nonce } = await readJson(rc.request, AppleBrowserFinish);
  // Claim exactly once, and only for the app which initiated this request.
  const row = await rc.env.DB.prepare(
    "DELETE FROM apple_signin_attempts WHERE state=? AND ticket_hash=? AND nonce_hash=? AND expires_at>? RETURNING code",
  ).bind(state, await sha256Hex(ticket), await sha256Hex(nonce), identityDeps.now()).first<{ code: string | null }>();
  if (!row) throw invalid();
  if (!row.code) return new Response(null, { status: 204 });
  const result = await identityDeps.fetch(APPLE_TOKEN_URL, {
    method: "POST",
    redirect: "error",
    headers: { "content-type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({
      client_id: clientId, client_secret: await appleClientSecret(rc.env, identityDeps.now(), clientId),
      code: row.code, grant_type: "authorization_code", redirect_uri: redirect,
    }).toString(),
  });
  if (!result.ok) throw invalid();
  const grant = await result.json() as { id_token?: string; refresh_token?: string };
  if (!grant.id_token || !grant.refresh_token) throw invalid();
  const id = await verifyIdentityToken(grant.id_token, nonce, { ...appleConfig(), audiences: [clientId] });
  return signIn(rc, "apple", id.subject, undefined, { clientId, refreshToken: grant.refresh_token });
}
