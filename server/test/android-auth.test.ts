import { createExecutionContext, waitOnExecutionContext } from "cloudflare:test";
import { env } from "cloudflare:workers";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { AuthSession } from "../src/api";
import { APPLE_REVOKE_URL, APPLE_TOKEN_URL } from "../src/apple-revoke";
import { APPLE_BUNDLE_ID, APPLE_JWKS_URL, identityDeps } from "../src/identity";
import worker from "../src/index";
import { decodeJwt, sha256Hex } from "../src/jwt";
import { appleClaims, GOOGLE_CLIENT_ID, googleClaims, installFakes, mintJwt, NOW, RAW_NONCE } from "./auth-helpers";

const BASE = "https://server.test";
const APPLE_SERVICE_ID = "dev.tavtav.service";
const APPLE_RETURN_URL = `${BASE}/auth/apple/return`;
const GOOGLE_WEB_CLIENT_ID = "test-web-client.apps.googleusercontent.com";
const APPLE_CODE = "one-time-apple-code";
const APPLE_REFRESH_TOKEN = "android-apple-refresh";
const ONE_HOUR_MS = 60 * 60 * 1000;

type TestEnv = typeof env & { APPLE_SERVICE_ID?: string; APPLE_RETURN_URL?: string };
type Handoff = { state: string; ticket: string };

let fakes: Awaited<ReturnType<typeof installFakes>>;
let ipSequence = 0;
let clientIP: string;

beforeEach(async () => {
  fakes = await installFakes();
  clientIP = `192.0.2.${++ipSequence}`;
  vi.spyOn(console, "log").mockImplementation(() => {});
  vi.spyOn(console, "warn").mockImplementation(() => {});
});

afterEach(() => {
  fakes.restore();
  vi.restoreAllMocks();
});

async function post(bindings: TestEnv, path: string, data: object): Promise<Response> {
  const form = data instanceof URLSearchParams;
  const ctx = createExecutionContext();
  const request = new Request(`${BASE}${path}`, {
    method: "POST",
    headers: {
      "content-type": form ? "application/x-www-form-urlencoded" : "application/json",
      "cf-connecting-ip": clientIP,
    },
    body: form ? data.toString() : JSON.stringify(data),
  });
  const res = await worker.fetch(request as never, bindings, ctx);
  await waitOnExecutionContext(ctx);
  return res;
}

async function session(res: Response): Promise<AuthSession> {
  expect(res.status).toBe(200);
  return AuthSession.parse(await res.json());
}

async function appleEnv(): Promise<TestEnv> {
  const pair = (await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, [
    "sign",
    "verify",
  ])) as CryptoKeyPair;
  const der = new Uint8Array(await crypto.subtle.exportKey("pkcs8", pair.privateKey) as ArrayBuffer);
  const b64 = btoa(String.fromCharCode(...der)).replace(/(.{64})/g, "$1\n");
  return {
    ...env,
    APPLE_SERVICE_ID,
    APPLE_RETURN_URL,
    APPLE_TEAM_ID: "TEAM123456",
    APPLE_KEY_ID: "KEY1234567",
    APPLE_PRIVATE_KEY: `-----BEGIN PRIVATE KEY-----\n${b64}\n-----END PRIVATE KEY-----\n`,
  };
}

async function startApple(bindings: TestEnv): Promise<string> {
  const nonceHash = await sha256Hex(RAW_NONCE);
  const res = await post(bindings, "/v1/auth/apple/start", { nonceHash });
  expect(res.status).toBe(200);
  const { url } = (await res.json()) as { url: string };
  const authorize = new URL(url);
  expect(authorize.origin + authorize.pathname).toBe("https://appleid.apple.com/auth/authorize");
  expect(authorize.searchParams.get("client_id")).toBe(APPLE_SERVICE_ID);
  expect(authorize.searchParams.get("redirect_uri")).toBe(APPLE_RETURN_URL);
  expect(authorize.searchParams.get("response_mode")).toBe("form_post");
  expect(authorize.searchParams.get("nonce")).toBe(nonceHash);
  const state = authorize.searchParams.get("state");
  expect(state).toBeTruthy();
  return state!;
}

function returnFromApple(bindings: TestEnv, state: string): Promise<Response> {
  return post(bindings, "/auth/apple/return", new URLSearchParams({ state, code: APPLE_CODE }));
}

const handoffLink = /\bhref=["'][^"'<>\s]*(?:\?|&amp;)state=([^&"'\s]+)&amp;ticket=([A-Za-z0-9_-]{43})(?=["'#]|&amp;)/i;

async function readHandoff(res: Response, state: string): Promise<Handoff> {
  expect(res.status).toBe(200);
  expect(res.headers.get("content-type")).toMatch(/^text\/html\b/i);
  const page = await res.text();
  expect(page).not.toContain(APPLE_CODE);
  expect(page).not.toContain(RAW_NONCE);
  expect(page).toContain("scheme=dev.tavtav.android.debug;package=dev.tavtav.android.debug;end");
  const match = handoffLink.exec(page);
  expect(match, "callback HTML contains a state and a 43-character base64url ticket").not.toBeNull();
  expect(new URLSearchParams(`state=${match![1]}`).get("state")).toBe(state);
  return { state, ticket: match![2]! };
}

function finishApple(bindings: TestEnv, handoff: Handoff, nonce = RAW_NONCE): Promise<Response> {
  return post(bindings, "/v1/auth/apple/finish", { ...handoff, nonce });
}

async function mockAppleCodeExchange(subject: string, audience = APPLE_SERVICE_ID) {
  const idToken = await mintJwt(
    fakes.apple[0]!,
    await appleClaims(subject, { aud: audience, exp: Math.floor((NOW + 2 * ONE_HOUR_MS) / 1000) }),
  );
  fakes.routes.set(APPLE_TOKEN_URL, () =>
    Response.json({ id_token: idToken, refresh_token: APPLE_REFRESH_TOKEN, access_token: "apple-access" }),
  );
}

const appleExchanges = () => fakes.calls.filter(({ url }) => url === APPLE_TOKEN_URL);
const rejectionStatuses = [400, 401, 403, 404, 409, 410, 422];

async function expectNoHandoff(res: Response) {
  expect([200, ...rejectionStatuses]).toContain(res.status);
  expect(await res.text()).not.toMatch(/[?&](?:amp;)?ticket=/i);
}

describe("Android Sign in with Apple", () => {
  it("exchanges the code and signs into the same account as native Apple", async () => {
    const bindings = await appleEnv();
    const subject = "apple-cross-platform";
    const identityToken = await mintJwt(fakes.apple[0]!, await appleClaims(subject));
    const native = await session(await post(bindings, "/v1/auth/apple", { identityToken, nonce: RAW_NONCE }));
    expect(native.isNewAccount).toBe(true);

    await mockAppleCodeExchange(subject);
    const state = await startApple(bindings);
    const handoff = await readHandoff(await returnFromApple(bindings, state), state);
    const android = await session(await finishApple(bindings, handoff));
    expect(android.isNewAccount).toBe(false);
    expect(android.account).toEqual(native.account);
    expect(android.refreshToken).not.toBe(native.refreshToken);

    const exchanges = appleExchanges();
    expect(exchanges).toHaveLength(1);
    const form = new URLSearchParams(exchanges[0]!.body);
    expect(Object.fromEntries(form)).toMatchObject({
      code: APPLE_CODE,
      client_id: APPLE_SERVICE_ID,
      redirect_uri: APPLE_RETURN_URL,
      grant_type: "authorization_code",
    });
    expect(decodeJwt(form.get("client_secret")!).claims).toMatchObject({
      iss: "TEAM123456",
      sub: APPLE_SERVICE_ID,
      aud: "https://appleid.apple.com",
    });
    const web = await bindings.DB.prepare(
      "SELECT client_id, refresh_token FROM apple_web_grants WHERE account_id = ?",
    ).bind(native.account.id).first();
    expect(web).toEqual({ client_id: APPLE_SERVICE_ID, refresh_token: APPLE_REFRESH_TOKEN });
    const nativeGrant = await bindings.DB.prepare(
      "SELECT provider_refresh_token FROM account_identities WHERE provider = 'apple' AND subject = ?",
    ).bind(subject).first();
    expect(nativeGrant?.provider_refresh_token).toBeNull();
  });

  it("revokes native and web grants with their respective client IDs on deletion", async () => {
    const bindings = await appleEnv();
    const subject = "apple-delete-both";
    await mockAppleCodeExchange(subject);
    const state = await startApple(bindings);
    const handoff = await readHandoff(await returnFromApple(bindings, state), state);
    const android = await session(await finishApple(bindings, handoff));
    await bindings.DB.prepare(
      "UPDATE account_identities SET provider_refresh_token='native-refresh' WHERE subject=?",
    ).bind(subject).run();
    fakes.routes.set(APPLE_REVOKE_URL, () => new Response(null, { status: 200 }));
    const ctx = createExecutionContext();
    const response = await worker.fetch(new Request(BASE + "/v1/account", {
      method: "DELETE", headers: { authorization: "Bearer " + android.accessToken, "cf-connecting-ip": clientIP },
    }) as never, bindings, ctx);
    await waitOnExecutionContext(ctx);
    expect(response.status).toBe(204);
    const revoked = fakes.calls.filter(call => call.url === APPLE_REVOKE_URL).map(call => {
      const body = new URLSearchParams(call.body);
      const client = body.get("client_id");
      expect(decodeJwt(body.get("client_secret")!).claims.sub).toBe(client);
      return [client, body.get("token")];
    });
    expect(revoked).toEqual(expect.arrayContaining([
      [APPLE_SERVICE_ID, APPLE_REFRESH_TOKEN], [APPLE_BUNDLE_ID, "native-refresh"],
    ]));
    expect(await bindings.DB.prepare("SELECT 1 FROM apple_web_grants WHERE account_id=?")
      .bind(android.account.id).first()).toBeNull();
  });

  it("returns an explicit cancellation once, without an exchange", async () => {
    const bindings = await appleEnv();
    const state = await startApple(bindings);
    const res = await post(bindings, "/auth/apple/return", new URLSearchParams({ state, error: "user_cancelled_authorize" }));
    const handoff = await readHandoff(res, state);
    await expectNoHandoff(await returnFromApple(bindings, state));
    expect((await finishApple(bindings, handoff)).status).toBe(204);
    expect((await finishApple(bindings, handoff)).status).toBe(401);
    expect(appleExchanges()).toHaveLength(0);
  });

  it("preserves the handoff after a wrong nonce and rejects replay after success", async () => {
    const bindings = await appleEnv();
    await mockAppleCodeExchange("apple-single-use");
    const state = await startApple(bindings);
    const handoff = await readHandoff(await returnFromApple(bindings, state), state);

    expect(rejectionStatuses).toContain((await finishApple(bindings, handoff, "wrong-0123456789abcdef")).status);
    expect((await session(await finishApple(bindings, handoff))).isNewAccount).toBe(true);
    expect(rejectionStatuses).toContain((await finishApple(bindings, handoff)).status);
    expect(appleExchanges()).toHaveLength(1);
  });

  it("rejects a callback with an unrelated state before exchanging its code", async () => {
    const bindings = await appleEnv();
    await mockAppleCodeExchange("apple-state-mismatch");
    const state = await startApple(bindings);
    const last = state.endsWith("A") ? "B" : "A";
    await expectNoHandoff(await returnFromApple(bindings, state.slice(0, -1) + last));
    expect(appleExchanges()).toHaveLength(0);
    await readHandoff(await returnFromApple(bindings, state), state);
  });

  it("rejects expired state at callback and an expired ticket at finish", async () => {
    const bindings = await appleEnv();
    await mockAppleCodeExchange("apple-expiry");
    const pending = await startApple(bindings);
    const completed = await startApple(bindings);
    const handoff = await readHandoff(await returnFromApple(bindings, completed), completed);
    const exchangesBeforeExpiry = appleExchanges().length;

    identityDeps.now = () => NOW + ONE_HOUR_MS;
    await expectNoHandoff(await returnFromApple(bindings, pending));
    expect(appleExchanges()).toHaveLength(exchangesBeforeExpiry);
    expect(rejectionStatuses).toContain((await finishApple(bindings, handoff)).status);
  });

  it("fails closed when the Apple web configuration is missing", async () => {
    const bindings = await appleEnv();
    for (const missing of ["APPLE_SERVICE_ID", "APPLE_RETURN_URL", "APPLE_PRIVATE_KEY"] as const) {
      const res = await post({ ...bindings, [missing]: undefined }, "/v1/auth/apple/start", {
        nonceHash: await sha256Hex(RAW_NONCE),
      });
      expect(res.status, missing).toBe(503);
    }
    expect(fakes.calls).toHaveLength(0);
  });

  it("rejects a signed token for the native audience in the web flow", async () => {
    const bindings = await appleEnv();
    await mockAppleCodeExchange("apple-native-audience", APPLE_BUNDLE_ID);
    const state = await startApple(bindings);
    const callback = await returnFromApple(bindings, state);
    const html = await callback.text();
    const link = handoffLink.exec(html);
    if (link) {
      expect(rejectionStatuses).toContain((await finishApple(bindings, { state, ticket: link[2]! })).status);
    } else {
      expect([200, ...rejectionStatuses]).toContain(callback.status);
      expect(html).not.toMatch(/[?&](?:amp;)?ticket=/i);
    }
    expect(appleExchanges()).toHaveLength(1);
    expect(fakes.calls.some(({ url }) => url === APPLE_JWKS_URL)).toBe(true);
  });
});

it("signs a returning Google account in through the configured Android web client", async () => {
  const bindings = { ...env, GOOGLE_CLIENT_IDS: `${GOOGLE_CLIENT_ID}, ${GOOGLE_WEB_CLIENT_ID}` };
  const subject = "google-cross-platform";
  const nativeToken = await mintJwt(fakes.google[0]!, await googleClaims(subject));
  const native = await session(await post(bindings, "/v1/auth/google", { idToken: nativeToken, nonce: RAW_NONCE }));
  expect(native.isNewAccount).toBe(true);

  const idToken = await mintJwt(
    fakes.google[0]!,
    await googleClaims(subject, { aud: GOOGLE_WEB_CLIENT_ID, azp: GOOGLE_WEB_CLIENT_ID }),
  );
  const android = await session(await post(bindings, "/v1/auth/google", { idToken, nonce: RAW_NONCE }));
  expect(android.isNewAccount).toBe(false);
  expect(android.account).toEqual(native.account);
});
