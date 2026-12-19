// Platform-specific minimum versions and the independent match starter rule.
import { createExecutionContext, runInDurableObject, waitOnExecutionContext } from "cloudflare:test";
import { env } from "cloudflare:workers";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { clientVersion, isBelowMinimum, minimumForClient, parseVersion } from "../src/client-version";
import worker from "../src/index";
import type { MatchRoom } from "../src/match-room";

beforeEach(() => {
  vi.spyOn(console, "log").mockImplementation(() => {});
  vi.spyOn(console, "warn").mockImplementation(() => {});
});
afterEach(() => vi.restoreAllMocks());

describe("client version", () => {
  it("reads versions and the app's header", () => {
    expect(parseVersion("1.0.3")).toEqual([1, 0, 3]);
    expect(parseVersion("1.1")).toEqual([1, 1, 0]);
    expect(parseVersion("")).toBeNull();
    expect(parseVersion("beta")).toBeNull();
    expect(clientVersion("ios/1.0.2 (330)")).toEqual([1, 0, 2]);
    expect(clientVersion("curl/8.0")).toEqual([8, 0, 0]);
    expect(clientVersion(null)).toBeNull();
  });

  it("refuses only a readable version below a set minimum", () => {
    expect(isBelowMinimum("ios/1.0.2 (330)", "1.0.3")).toBe(true);
    expect(isBelowMinimum("ios/0.9.9 (1)", "1.0.3")).toBe(true);
    expect(isBelowMinimum("ios/1.0.3 (1)", "1.0.3")).toBe(false);
    expect(isBelowMinimum("ios/1.1 (1)", "1.0.3")).toBe(false);
    expect(isBelowMinimum("ios/2.0.0 (1)", "1.0.3")).toBe(false);
    expect(isBelowMinimum("ios/1.0.2 (330)", "")).toBe(false);
    expect(isBelowMinimum("ios/1.0.2 (330)", undefined)).toBe(false);
    expect(isBelowMinimum(null, "1.0.3")).toBe(false);
  });

  it("can raise or disable either minimum independently", () => {
    const versions = { MIN_IOS_VERSION: "1.0.3", MIN_ANDROID_VERSION: "2.0" };
    const blocked = (client: string) => isBelowMinimum(client, minimumForClient(client, versions));
    expect(blocked("ios/1.1")).toBe(false);
    expect(blocked(" Android/1.1 (900) ")).toBe(true);
    versions.MIN_ANDROID_VERSION = "";
    expect(blocked("android/0.1")).toBe(false);
    expect(blocked("ios/0.1")).toBe(true);
    expect(blocked("other/0.1")).toBe(true);
    versions.MIN_IOS_VERSION = "";
    versions.MIN_ANDROID_VERSION = "0.2";
    expect(blocked("ios/0.1")).toBe(false);
    expect(blocked("android/0.1")).toBe(true);
  });

  it("answers an older app 426 upgrade_required on /v1, never /health", async () => {
    const gated = { ...env, MIN_IOS_VERSION: "1.0.3", MIN_ANDROID_VERSION: "0.1.0" } as typeof env;
    const fetch = async (path: string, client?: string) => {
      const ctx = createExecutionContext();
      const headers: Record<string, string> = { "cf-connecting-ip": "10.9.9.9" };
      if (client) headers["x-tavtav-client"] = client;
      const res = await worker.fetch(new Request(`https://server.test${path}`, { headers }) as never, gated, ctx);
      await waitOnExecutionContext(ctx);
      return res;
    };
    const old = await fetch("/v1/account", "ios/1.0.2 (330)");
    expect(old.status).toBe(426);
    expect(await old.json()).toMatchObject({ error: { code: "upgrade_required", message: expect.stringContaining("1.0.3") } });
    const oldAndroid = await fetch("/v1/account", "android/0.0.9 (1)");
    expect(oldAndroid.status).toBe(426);
    expect(await oldAndroid.json()).toMatchObject({ error: { code: "upgrade_required", message: expect.stringContaining("0.1.0") } });
    // A current app gets past the gate (here: no token → 401).
    expect((await fetch("/v1/account", "ios/1.0.3 (1)")).status).toBe(401);
    expect((await fetch("/v1/account", "android/0.1 (1)")).status).toBe(401);
    expect((await fetch("/v1/account", "android/0.2.0 (2)")).status).toBe(401);
    expect((await fetch("/v1/account", "android/beta")).status).toBe(401);
    expect((await fetch("/v1/account")).status).toBe(401);
    expect((await fetch("/health", "ios/1.0.2 (330)")).status).toBe(200);
    expect((await fetch("/health", "android/0.0.9 (1)")).status).toBe(200);
  });

  it("stores the rule with a new match and shows it in the snapshot", async () => {
    const stub = env.MATCH_ROOM.getByName("m_starterrule01");
    await runInDurableObject(stub, async (room: MatchRoom) => {
      room.starterRule = () => "loser";
      const made = await room.create({
        matchID: "m_starterrule01",
        variant: "portes",
        targetWins: 2,
        creator: { id: "acc_alex", displayName: "Alex" },
      } as never);
      expect(made.ok && made.value.starterRule).toBe("loser");
      room.starterRule = () => null;
      const resumed = await room.load("acc_alex");
      expect(resumed.ok && resumed.value.starterRule).toBe("loser");
    });
    const plain = env.MATCH_ROOM.getByName("m_starterrule02");
    await runInDurableObject(plain, async (room: MatchRoom) => {
      room.starterRule = () => null;
      const made = await room.create({
        matchID: "m_starterrule02",
        variant: "portes",
        targetWins: 2,
        creator: { id: "acc_alex", displayName: "Alex" },
      } as never);
      expect(made.ok && "starterRule" in made.value).toBe(false);
      room.starterRule = () => "loser";
      const resumed = await room.load("acc_alex");
      expect(resumed.ok && "starterRule" in resumed.value).toBe(false);
    });
  });
});
