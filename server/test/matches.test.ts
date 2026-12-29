// Matches (#286): the OnlineMatchService operations through the Worker + MatchRoom
// (turn rules, optimistic concurrency, outcomes, requests, the dice slider, server
// rolls + verification, lobby index, WebSocket events, account deletion).
import { runDurableObjectAlarm, runInDurableObject } from "cloudflare:test";
import { env, exports } from "cloudflare:workers";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  ApiError,
  AuthSession,
  DiceHandicap,
  MatchListResponse,
  MatchSnapshot,
  RollRecord,
  ServerMessage,
} from "../src/api";
import { face } from "../src/dice";
import { TURN_TIMEOUT_MS, type MatchRoom } from "../src/match-room";
import { markNameChosen } from "./lobby-helpers";

const BASE = "https://server.test";
// A fresh client IP per request keeps the per-IP limiter (120/min) out of the way.
const octet = () => Math.floor(Math.random() * 250);
let seq = 0;

beforeEach(() => {
  vi.spyOn(console, "log").mockImplementation(() => {});
  vi.spyOn(console, "warn").mockImplementation(() => {});
});
afterEach(() => vi.restoreAllMocks());

function call(method: string, path: string, body?: unknown, token?: string, headers: Record<string, string> = {}) {
  const h: Record<string, string> = { "cf-connecting-ip": `10.${octet()}.${octet()}.${octet()}`, ...headers };
  if (body !== undefined) h["content-type"] = "application/json";
  if (token) h.authorization = `Bearer ${token}`;
  return exports.default.fetch(`${BASE}${path}`, {
    method,
    headers: h,
    body: body === undefined ? undefined : JSON.stringify(body),
  });
}

async function ok<T>(res: Response, schema: { parse: (v: unknown) => T }, status = 200): Promise<T> {
  const body = await res.json();
  expect(res.status, JSON.stringify(body)).toBe(status);
  return schema.parse(body);
}

async function fails(res: Response, status: number, code: string, path?: string) {
  const body = ApiError.parse(await res.json()).error;
  expect({ status: res.status, code: body.code }).toEqual({ status, code });
  if (path) expect(body.path).toBe(path);
  return body;
}

interface Player {
  id: string;
  token: string;
  name: string;
}

async function player(name: string): Promise<Player> {
  const s = await ok(
    await call("POST", "/v1/auth/dev", { subject: `m${Date.now()}-${seq++}`, displayName: name }),
    AuthSession,
  );
  await markNameChosen(s.account.id);
  return { id: s.account.id, token: s.accessToken, name };
}

const b64 = (value: unknown) => btoa(String.fromCharCode(...new TextEncoder().encode(JSON.stringify(value))));
const decode = (data: string) => JSON.parse(new TextDecoder().decode(Uint8Array.from(atob(data), (c) => c.charCodeAt(0))));

/** An OnlineMatchPayload-shaped blob with these plies' dice (the server reads only those). */
function payload(games: [number, number][][], extra: Record<string, unknown> = {}): string {
  return b64({
    schemaVersion: 2,
    targetWins: 2,
    startingPlayer: "W",
    colorByPlayerID: {},
    variant: "plakoto",
    games: games.map((plies) => ({ plies: plies.map(([die1, die2]) => ({ die1, die2, halfMoves: [] })) })),
    ...extra,
  });
}

/** A and B in an accepted plakoto best-of-three (A = White, holding the turn). */
async function started(variant = "plakoto") {
  const a = await player("Alice");
  const b = await player("Βασίλης");
  const snap = await ok(
    await call("POST", "/v1/matches", { variant, targetWins: 2, opponentID: b.id }, a.token),
    MatchSnapshot,
    201,
  );
  await ok(await call("POST", `/v1/matches/${snap.matchID}/accept`, undefined, b.token), MatchSnapshot);
  return { a, b, id: snap.matchID, snap };
}

const roll = async (p: Player, id: string, gameIndex: number, plyIndex: number, rollValues?: number[]) =>
  ok(await call("POST", `/v1/matches/${id}/roll`, { gameIndex, plyIndex, rollValues }, p.token), RollRecord);

const write = (p: Player, id: string, op: string, baseRevision: number, data: string, extra = {}) =>
  call("POST", `/v1/matches/${id}/${op}`, { baseRevision, data, ...extra }, p.token);

const load = async (p: Player, id: string) => ok(await call("GET", `/v1/matches/${id}`, undefined, p.token), MatchSnapshot);

const indexRow = (id: string, account: string) =>
  env.DB.prepare("SELECT state, outcome, opponent_id FROM match_index WHERE match_id = ? AND account_id = ?")
    .bind(id, account)
    .first<{ state: string; outcome: string; opponent_id: string | null }>();

describe("create, load, accept, decline", () => {
  it("creates a direct challenge: creator White on turn, opponent invited, both indexed", async () => {
    const a = await player("Alice");
    const b = await player("Bob");
    const snap = await ok(
      await call("POST", "/v1/matches", { variant: "plakoto", targetWins: 2, opponentID: b.id }, a.token),
      MatchSnapshot,
      201,
    );
    expect(snap).toMatchObject({
      revision: 0,
      variant: "plakoto",
      targetWins: 2,
      startingPlayer: "W", // house Plakoto: White starts
      data: null,
      currentPlayerID: a.id,
      isEnded: false,
      diceHandicap: { whiteLevel: 0, rev: 0 },
      lastRoll: null,
      requests: [],
    });
    expect(snap.matchID).toMatch(/^m_[A-Za-z0-9_-]{12}$/);
    expect(snap.participants).toEqual([
      { playerID: a.id, displayName: "Alice", color: "W", status: "active", outcome: "none", rating: { value: 1500, provisional: true, ratedMatches: 0 } },
      { playerID: b.id, displayName: "Bob", color: "B", status: "invited", outcome: "none", rating: { value: 1500, provisional: true, ratedMatches: 0 } },
    ]);
    // The creator may play its first turn before the seat is accepted (as with GameKit).
    expect(await indexRow(snap.matchID, a.id)).toEqual({ state: "yourTurn", outcome: "none", opponent_id: b.id });
    expect(await indexRow(snap.matchID, b.id)).toMatchObject({ state: "invited", opponent_id: a.id });

    // Seat 1 accepts (twice is fine); the creator's lobby row turns to "your turn".
    const accepted = await ok(await call("POST", `/v1/matches/${snap.matchID}/accept`, undefined, b.token), MatchSnapshot);
    expect(accepted.participants[1]!.status).toBe("active");
    await ok(await call("POST", `/v1/matches/${snap.matchID}/accept`, undefined, b.token), MatchSnapshot);
    expect(await indexRow(snap.matchID, a.id)).toMatchObject({ state: "yourTurn" });
    expect(await indexRow(snap.matchID, b.id)).toMatchObject({ state: "theirTurn" });
  });

  it("draws the starter for variants with a random first move, and opens a matching seat", async () => {
    const a = await player("Alice");
    const starters = new Set<string>();
    for (let i = 0; i < 24 && starters.size < 2; i++) {
      const s = await ok(await call("POST", "/v1/matches", { variant: "fevga", targetWins: 1 }, a.token), MatchSnapshot, 201);
      starters.add(s.startingPlayer);
      expect(s.participants[1]).toEqual({ playerID: null, displayName: null, color: "B", status: "matching", outcome: "none" });
    }
    expect([...starters].sort()).toEqual(["B", "W"]);
  });

  it("refuses strangers, unknown matches, unknown opponents and yourself", async () => {
    const { id } = await started();
    const c = await player("Eve");
    await fails(await call("GET", `/v1/matches/${id}`, undefined, c.token), 403, "forbidden");
    await fails(await call("GET", "/v1/matches/m_nope00000000", undefined, c.token), 404, "not_found");
    await fails(await call("GET", "/v1/matches/bad.id", undefined, c.token), 404, "not_found");
    await fails(await call("GET", `/v1/matches/${id}`), 401, "unauthorized");
    await fails(
      await call("POST", "/v1/matches", { variant: "plakoto", targetWins: 1, opponentID: "acc_nobody" }, c.token),
      404,
      "not_found",
      "opponentID",
    );
    await fails(
      await call("POST", "/v1/matches", { variant: "plakoto", targetWins: 1, opponentID: c.id }, c.token),
      400,
      "bad_request",
      "opponentID",
    );
  });

  it("decline ends the match", async () => {
    const a = await player("Alice");
    const b = await player("Bob");
    const snap = await ok(
      await call("POST", "/v1/matches", { variant: "portes", targetWins: 1, opponentID: b.id }, a.token),
      MatchSnapshot,
      201,
    );
    expect((await call("POST", `/v1/matches/${snap.matchID}/decline`, undefined, b.token)).status).toBe(204);
    const after = await load(a, snap.matchID);
    expect(after).toMatchObject({ isEnded: true, currentPlayerID: null });
    expect(after.participants[1]!.status).toBe("declined");
    // #301: a declined challenge can't be accepted any more.
    await fails(await call("POST", `/v1/matches/${snap.matchID}/accept`, undefined, b.token), 410, "invite_unavailable");
    expect(await indexRow(snap.matchID, a.id)).toMatchObject({ state: "ended" });
  });
});

describe("turns, revisions, server rolls", () => {
  it("plays turns: only the turn holder rolls and writes; dice must be the server's", async () => {
    const { a, b, id } = await started();
    await fails(await call("POST", `/v1/matches/${id}/roll`, { gameIndex: 0, plyIndex: 1 }, b.token), 409, "not_your_turn");
    await fails(await write(b, id, "end-turn", 0, payload([[]])), 409, "not_your_turn");

    // Opening write, then A's first roll; asking again never rerolls.
    const opened = await ok(await write(a, id, "save-turn", 0, payload([[]])), MatchSnapshot);
    expect(opened.revision).toBe(1);
    const r0 = await roll(a, id, 0, 0);
    expect(r0).toMatchObject({ gameIndex: 0, plyIndex: 0, player: "W" });
    expect(r0.weighted).toBeUndefined();
    expect(await roll(a, id, 0, 0)).toEqual(r0);
    // The waiting player may ask for a game's first roll too: the same answer (A's roll).
    expect(await roll(b, id, 0, 0)).toEqual(r0);
    expect((await load(b, id)).lastRoll).toEqual(r0);

    // Only the ply the game waits for.
    await fails(await call("POST", `/v1/matches/${id}/roll`, { gameIndex: 0, plyIndex: 3 }, a.token), 400, "bad_request", "plyIndex");

    // Wrong dice, a ply without a roll: refused.
    // Change only one die. Changing both could turn 5–6 into the same valid roll, 6–5.
    const wrong: [number, number] = [r0.die1 === 6 ? 5 : 6, r0.die2];
    await fails(await write(a, id, "end-turn", 1, payload([[wrong]])), 400, "bad_request", "data");
    await fails(await write(a, id, "end-turn", 1, payload([[[r0.die1, r0.die2], [1, 1]]])), 400, "bad_request", "data");

    const ended = await ok(await write(a, id, "end-turn", 1, payload([[[r0.die1, r0.die2]]])), MatchSnapshot);
    expect(ended).toMatchObject({ revision: 2, currentPlayerID: b.id });
    expect(await indexRow(id, a.id)).toMatchObject({ state: "theirTurn" });
    expect(await indexRow(id, b.id)).toMatchObject({ state: "yourTurn" });

    // The same end-turn again (lost reply) is answered, not refused.
    const again = await ok(await write(a, id, "end-turn", 1, payload([[[r0.die1, r0.die2]]])), MatchSnapshot);
    expect(again.revision).toBe(2);

    // B can't rewrite A's ply, nor claim A's later rolls as its own.
    const r1 = await roll(b, id, 0, 1);
    expect(r1.player).toBe("B");
    await fails(await call("POST", `/v1/matches/${id}/roll`, { gameIndex: 0, plyIndex: 1 }, a.token), 400, "bad_request", "plyIndex");
    await fails(await write(b, id, "end-turn", 2, payload([[wrong, [r1.die1, r1.die2]]])), 400, "bad_request", "data");
    const b1 = await ok(await write(b, id, "end-turn", 2, payload([[[r0.die1, r0.die2], [r1.die1, r1.die2]]])), MatchSnapshot);
    expect(b1).toMatchObject({ revision: 3, currentPlayerID: a.id });
  });

  it("rejects a stale revision and keeps the state", async () => {
    const { a, id } = await started();
    await ok(await write(a, id, "save-turn", 0, payload([[]])), MatchSnapshot);
    const r = await roll(a, id, 0, 0);
    const live = payload([[]], { liveTurn: { gameIndex: 0, plyIndex: 0, player: "W", die1: r.die1, die2: r.die2, halfMoves: [], seq: 1 } });
    const body = await fails(await write(a, id, "save-turn", 0, live), 409, "stale_revision");
    expect(body.message).toMatch(/baseRevision 0/);
    expect((await load(a, id)).revision).toBe(1);
    await ok(await write(a, id, "save-turn", 1, live), MatchSnapshot);
  });

  it("lets the starter of the next game roll its first ply before its write lands", async () => {
    const { a, id } = await started();
    await ok(await write(a, id, "save-turn", 0, payload([[]])), MatchSnapshot);
    const next = await roll(a, id, 1, 0);
    expect(next).toMatchObject({ gameIndex: 1, plyIndex: 0 });
    // Game 0's first ply now has no roll: a payload with it is refused, game 1's is fine.
    await fails(await write(a, id, "save-turn", 1, payload([[[1, 1]], []])), 400, "bad_request", "data");
  });

  it("lets either player draw a game's first roll, always as the starter's", async () => {
    // The match's first game, before any write: B (waiting) rolls it, for A (White).
    const first = await started();
    const r0 = await roll(first.b, first.id, 0, 0);
    expect(r0).toMatchObject({ gameIndex: 0, plyIndex: 0, player: "W" });
    expect(await roll(first.a, first.id, 0, 0)).toEqual(r0);
    // A's write with that roll is accepted (it is A's ply).
    await ok(await write(first.a, first.id, "end-turn", 0, payload([[[r0.die1, r0.die2]]])), MatchSnapshot);

    // A next game already in the payload (empty, A to start): B may roll its first ply.
    const { a, b, id } = await started();
    const g0 = await roll(a, id, 0, 0);
    await ok(await write(a, id, "end-turn", 0, payload([[[g0.die1, g0.die2]]])), MatchSnapshot);
    const g1 = await roll(b, id, 0, 1);
    // B ends game 0 and hands game 1 (empty, in the payload) to A.
    await ok(
      await write(b, id, "end-turn", 1, payload([[[g0.die1, g0.die2], [g1.die1, g1.die2]], []])),
      MatchSnapshot,
    );
    const opening = await roll(b, id, 1, 0);
    expect(opening).toMatchObject({ gameIndex: 1, plyIndex: 0, player: "W" });
    expect(await roll(a, id, 1, 0)).toEqual(opening);
    // Not a later ply, and not a game the server doesn't know yet.
    await fails(await call("POST", `/v1/matches/${id}/roll`, { gameIndex: 1, plyIndex: 1 }, b.token), 409, "not_your_turn");
    await fails(await call("POST", `/v1/matches/${id}/roll`, { gameIndex: 2, plyIndex: 0 }, b.token), 409, "not_your_turn");
  });

  it("checks the body and the payload", async () => {
    const { a, id } = await started();
    await fails(await write(a, id, "end-turn", 0, "not base64!"), 400, "bad_request", "data");
    await fails(await write(a, id, "end-turn", 0, b64({ games: "x" })), 400, "bad_request", "data");
    await fails(await write(a, id, "end-turn", 0, btoa("{")), 400, "bad_request", "data");
  });
});

describe("online turn deadline", () => {
  it("starts at acceptance, ignores rolls and live saves, and closes a one-sided match unrated", async () => {
    const { a, b, id, snap } = await started();
    expect(snap.turnDeadline).toBeUndefined();
    const opened = await load(a, id);
    const due = opened.turnDeadline!;
    // The timestamp and deadline are sampled separately, so a millisecond may
    // elapse between them without changing the one-hour timeout policy.
    expect(due - opened.updatedAt).toBeGreaterThanOrEqual(TURN_TIMEOUT_MS);
    expect(due - opened.updatedAt).toBeLessThanOrEqual(TURN_TIMEOUT_MS + 100);
    const stub = env.MATCH_ROOM.getByName(id);
    const now = async (ms: number) => runInDurableObject(stub, async (room: MatchRoom) => { room.now = () => ms; });
    await now(due - 1000);
    const live = await ok(await write(a, id, "save-turn", 0, payload([[]])), MatchSnapshot);
    expect(live.turnDeadline).toBe(due);
    const first = await roll(a, id, 0, 0);
    expect((await load(b, id)).turnDeadline).toBe(due);
    const passed = await ok(await write(a, id, "end-turn", 1, payload([[[first.die1, first.die2]]])), MatchSnapshot);
    expect(passed.turnDeadline).toBe(due - 1000 + TURN_TIMEOUT_MS);
    await now(passed.turnDeadline!);
    expect(await runDurableObjectAlarm(stub)).toBe(true);
    const ended = await load(b, id);
    expect(ended).toMatchObject({ isEnded: true, endReason: "notPlayed", rated: false });
    expect(ended.turnDeadline).toBeUndefined();
    expect(ended.participants.map((p) => p.outcome)).toEqual(["none", "none"]);
    expect(await indexRow(id, b.id)).toMatchObject({ state: "ended", outcome: "none" });
    const row = await env.DB.prepare("SELECT played FROM match_index WHERE match_id = ? AND account_id = ?")
      .bind(id, b.id).first<{ played: number }>();
    expect(row?.played).toBe(0);
  });

  it("ends the series as a rated loss for the turn holder and refuses a late write", async () => {
    const { a, b, id } = await started();
    await ok(await write(a, id, "save-turn", 0, payload([[]])), MatchSnapshot);
    const first = await roll(a, id, 0, 0);
    const game: [number, number][] = [[first.die1, first.die2]];
    await ok(await write(a, id, "end-turn", 1, payload([game])), MatchSnapshot);
    const second = await roll(b, id, 0, 1);
    game.push([second.die1, second.die2]);
    const running = await ok(await write(b, id, "end-turn", 2, payload([game])), MatchSnapshot);
    await runInDurableObject(env.MATCH_ROOM.getByName(id), async (room: MatchRoom) => {
      room.now = () => running.turnDeadline!;
    });
    await fails(await write(a, id, "end-match", 3, payload([game]), { outcome: "won" }), 409, "match_ended");
    const ended = await load(a, id);
    expect(ended).toMatchObject({ isEnded: true, endReason: "timeout", rated: true, revision: 4 });
    expect(ended.participants.map((p) => p.outcome)).toEqual(["timeExpired", "won"]);
    expect(ended.participants[0]?.ratingChange?.delta).toBeLessThan(0);
    expect((await load(b, id)).participants).toEqual(ended.participants);
    expect(await indexRow(id, a.id)).toMatchObject({ state: "ended", outcome: "timeExpired" });
  });
});

describe("resign a game", () => {
  const capable = { "x-tavtav-features": "takeback, resign-out-of-turn" };
  const resign = (id: string, body: unknown, p?: Player, headers: Record<string, string> = capable) =>
    call("POST", `/v1/matches/${id}/resign`, body, p?.token, headers);
  const advertise = (id: string, p: Player, headers: Record<string, string> = capable) =>
    call("GET", `/v1/matches/${id}`, undefined, p.token, headers).then(res => ok(res, MatchSnapshot));

  it("requires authentication and two active seats, then works before the first payload", async () => {
    const [a, b, outsider] = await Promise.all([player("Alice"), player("Bob"), player("Sam")]);
    const open = await ok(await call("POST", "/v1/matches", { variant: "portes", targetWins: 1 }, a.token), MatchSnapshot, 201);
    await fails(await resign(open.matchID, { gameIndex: 0 }, a), 403, "forbidden");
    const { matchID: id } = await ok(
      await call("POST", "/v1/matches", { variant: "portes", targetWins: 1, opponentID: b.id }, a.token),
      MatchSnapshot, 201,
    );
    await fails(await resign(id, { gameIndex: 0 }), 401, "unauthorized");
    await fails(await resign(id, { gameIndex: 0 }, outsider), 403, "forbidden");
    for (const seat of [a, b]) await fails(await resign(id, { gameIndex: 0 }, seat), 403, "forbidden");
    const started = await ok(await call("POST", `/v1/matches/${id}/accept`, undefined, b.token), MatchSnapshot);
    expect(started.data).toBeNull();
    await advertise(id, a);
    for (const gameIndex of [undefined, -1, 0.5, "0"]) {
      await fails(await resign(id, { gameIndex }, b), 400, "bad_request", "gameIndex");
    }
    await fails(await resign(id, { gameIndex: 1 }, b), 409, "stale_revision", "gameIndex");
    const done = await ok(await resign(id, { gameIndex: 0, data: "untrusted" }, b), MatchSnapshot);
    expect(done).toMatchObject({ revision: 1, isEnded: true, currentPlayerID: null, rated: false });
    expect(done.turnDeadline).toBeUndefined();
    expect(done.endReason).toBeUndefined();
    expect(done.participants.map((p) => [p.status, p.outcome])).toEqual([["done", "won"], ["done", "lost"]]);
    expect(decode(done.data!)).toEqual({
      schemaVersion: 2, variant: "portes", targetWins: 1, startingPlayer: started.startingPlayer,
      colorByPlayerID: { [a.id]: "W", [b.id]: "B" }, games: [{ plies: [], winnerRaw: "W", resigned: true }],
    });
    await fails(await resign(id, { gameIndex: 0 }, b), 409, "stale_revision", "gameIndex");
    expect(await load(a, id)).toEqual(done);
  });

  it("keeps confirmed plies and dice across a live save, then rates an ordinary loss exactly once", async () => {
    const { a, b, id } = await started();
    const stub = env.MATCH_ROOM.getByName(id);
    const first = await roll(a, id, 0, 0);
    const game: [number, number][] = [[first.die1, first.die2]];
    await ok(await write(a, id, "end-turn", 0, payload([game])), MatchSnapshot);
    const second = await roll(b, id, 0, 1);
    game.push([second.die1, second.die2]);
    const confirmed = await ok(await write(b, id, "end-turn", 1, payload([game])), MatchSnapshot);
    await runInDurableObject(stub, async (room: MatchRoom) => { room.now = () => confirmed.turnDeadline! - 1000; });
    const plies = decode(confirmed.data!).games[0].plies;
    await roll(a, id, 0, 2);
    await roll(a, id, 1, 0); // A speculative opening roll from the old turn holder.
    const preview = payload([game], {
      future: "α",
      games: [{ plies, extra: { note: "β" }, points: 2 }],
      liveTurn: { gameIndex: 0, plyIndex: 2, seq: 1 },
    });
    await advertise(id, a);
    const race = await Promise.all([
      call("POST", `/v1/matches/${id}/save-turn`, { baseRevision: 2, data: preview }, a.token, capable),
      resign(id, { gameIndex: 0 }, b),
    ]);
    const next = await ok(race[1], MatchSnapshot);
    if (race[0].ok) {
      expect(next.revision).toBe(4);
      expect(decode(next.data!)).toMatchObject({ future: "α", games: [{ extra: { note: "β" } }, {}] });
    } else {
      await fails(race[0], 409, "not_your_turn");
      expect(next.revision).toBe(3);
    }
    expect(next).toMatchObject({
      currentPlayerID: b.id, isEnded: false, lastRoll: second, turnDeadline: confirmed.turnDeadline! - 1000 + TURN_TIMEOUT_MS,
    });
    const { games, liveTurn } = decode(next.data!);
    expect(liveTurn).toBeUndefined();
    expect(games[0]).toMatchObject({ plies, winnerRaw: "W", resigned: true });
    expect(games[0]).not.toHaveProperty("points");
    expect(games[1]).toEqual({ plies: [] });
    expect(await roll(b, id, 1, 0)).toMatchObject({ player: "B" });
    // The new turn holder has the current revision but cannot erase or
    // rewrite the game that was settled by the opponent's resignation.
    const saved = decode(next.data!);
    await fails(await write(b, id, "save-turn", next.revision,
      b64({ ...saved, games: [{ plies: [] }] })), 400, "bad_request");
    await fails(await write(b, id, "save-turn", next.revision,
      b64({ ...saved, games: [{ ...games[0], winnerRaw: "B" }, games[1]] })), 400, "bad_request");
    await fails(await write(a, id, "save-turn", next.revision, preview), 409, "not_your_turn");
    await fails(await resign(id, { gameIndex: 0 }, a), 409, "stale_revision");
    await fails(await resign(id, { gameIndex: 0 }, b), 409, "stale_revision");

    await call("POST", `/v1/matches/${id}/requests`, { data: b64({}) }, a.token);
    const done = await ok(await resign(id, { gameIndex: 1 }, b), MatchSnapshot);
    expect(done).toMatchObject({
      isEnded: true, currentPlayerID: null, rated: true, requests: [], lastRoll: second,
      takeback: { state: "none", done: 0 },
    });
    expect(done.turnDeadline).toBeUndefined();
    expect(decode(done.data!).games).toEqual([games[0], { plies: [], winnerRaw: "W", resigned: true }]);
    expect(done.participants.map((p) => [p.outcome, p.ratingChange?.delta])).toEqual([["won", 20], ["lost", -20]]);
    expect(await indexRow(id, a.id)).toMatchObject({ state: "ended", outcome: "won" });
    await fails(await resign(id, { gameIndex: 1 }, b), 409, "stale_revision");
    expect(await env.DB.prepare("SELECT COUNT(*) AS n FROM match_ratings WHERE match_id = ?").bind(id).first("n")).toBe(2);
  });

  it("requires both clients to opt in on the waiting turn and allows legacy own-turn resignation", async () => {
    const { a, b, id } = await started();
    const preview = { "x-tavtav-client": "android/0.1.0", "x-tavtav-features": "takeback" };
    await advertise(id, a, preview);
    expect((await advertise(id, b)).canResignOutOfTurn).toBe(false);
    await fails(await resign(id, { gameIndex: 0 }, b), 409, "not_your_turn");
    expect((await advertise(id, a)).canResignOutOfTurn).toBe(false);
    expect((await advertise(id, b)).canResignOutOfTurn).toBe(true);
    await fails(await resign(id, { gameIndex: 0 }, b, preview), 409, "not_your_turn");
    await advertise(id, a, {}); // returning headerless client revokes the seat's opt-in
    const state = await advertise(id, b);
    expect(state).toMatchObject({ canResignOutOfTurn: false, revision: 0, data: null });
    await fails(await resign(id, { gameIndex: 0 }, b), 409, "not_your_turn");
    expect(await ok(await resign(id, { gameIndex: 0 }, a, {}), MatchSnapshot)).toMatchObject({ revision: 1 });
  });

  it("uses the stored loser-start rule, clears pending takeback and rejects duplicate concessions", async () => {
    const { a, b, id } = await started();
    await runInDurableObject(env.MATCH_ROOM.getByName(id), async (_room: MatchRoom, state) => {
      state.storage.sql.exec("UPDATE match SET starter_rule = 'loser' WHERE id = 1");
    });
    await advertise(id, b);
    const first = await roll(a, id, 0, 0);
    const data = payload([[[first.die1, first.die2]]]);
    await ok(await write(a, id, "end-turn", 0, data), MatchSnapshot);
    const asked = await ok(await call("POST", `/v1/matches/${id}/takeback`, { action: "ask" }, a.token), MatchSnapshot);
    expect(asked.takeback).toMatchObject({ state: "asked" });
    await call("POST", `/v1/matches/${id}/requests`, { data: b64({}) }, a.token);
    await call("POST", `/v1/matches/${id}/requests`, { data: b64({}) }, b.token);
    const results = await Promise.all([resign(id, { gameIndex: 0 }, a), resign(id, { gameIndex: 0 }, a)]);
    const next = await ok(results.find((r) => r.ok)!, MatchSnapshot);
    await fails(results.find((r) => !r.ok)!, 409, "stale_revision");
    expect(next).toMatchObject({ currentPlayerID: a.id, starterRule: "loser", revision: 2, requests: [] });
    expect(decode(next.data!)).toMatchObject({ loserStarts: true, games: [{ winnerRaw: "B", resigned: true }, { plies: [] }] });
    expect((await load(b, id)).requests).toEqual([]);
    await fails(await call("POST", `/v1/matches/${id}/takeback`, { action: "accept" }, b.token), 409, "takeback_unavailable");
    await fails(await write(a, id, "save-turn", 1, data), 409, "stale_revision");
  });

  it("rejects a resignation after an ordinary write advances the game", async () => {
    const { a, b, id } = await started();
    const data = payload([[], []], { games: [{ plies: [], drawn: true }, { plies: [] }] });
    await ok(await write(a, id, "end-turn", 0, data), MatchSnapshot);
    await fails(await resign(id, { gameIndex: 0 }, b), 409, "stale_revision");
    const next = await ok(await resign(id, { gameIndex: 1 }, b), MatchSnapshot);
    expect(next).toMatchObject({ currentPlayerID: a.id, isEnded: false });
    expect(decode(next.data!).games).toEqual([
      { plies: [], drawn: true }, { plies: [], winnerRaw: "W", resigned: true }, { plies: [] },
    ]);
  });
});

describe("match end and quit", () => {
  it("end-match gives the opponent the opposite outcome and locks the match", async () => {
    const { a, b, id } = await started();
    await ok(await write(a, id, "save-turn", 0, payload([[]])), MatchSnapshot);
    const r = await roll(a, id, 0, 0);
    const done = await ok(
      await write(a, id, "end-match", 1, payload([[[r.die1, r.die2]]]), { outcome: "won" }),
      MatchSnapshot,
    );
    expect(done).toMatchObject({ isEnded: true, currentPlayerID: null });
    expect(done.participants.map((p) => [p.status, p.outcome])).toEqual([
      ["done", "won"],
      ["done", "lost"],
    ]);
    await fails(await write(a, id, "save-turn", 2, payload([[]])), 409, "match_ended");
    await fails(await call("POST", `/v1/matches/${id}/dice`, { whiteLevel: 1, baseRev: 0 }, b.token), 409, "match_ended");
    expect(await indexRow(id, b.id)).toEqual({ state: "ended", outcome: "lost", opponent_id: a.id });
  });

  it("quit out of turn: the quitter's outcome is quit, the other seat wins", async () => {
    const { a, b, id } = await started();
    await fails(await call("POST", `/v1/matches/${id}/quit`, { inTurn: false }, a.token), 400, "bad_request", "inTurn");
    await fails(await call("POST", `/v1/matches/${id}/quit`, { inTurn: true }, a.token), 400, "bad_request", "baseRevision");
    const q = await ok(await call("POST", `/v1/matches/${id}/quit`, { inTurn: false }, b.token), MatchSnapshot);
    expect(q.isEnded).toBe(true);
    expect(q.participants.map((p) => p.outcome)).toEqual(["won", "quit"]);
    await fails(await call("POST", `/v1/matches/${id}/quit`, { inTurn: false }, b.token), 409, "match_ended");
  });

  it("quit in turn stores the final state (dice checked)", async () => {
    const { a, id } = await started();
    const q = await ok(await call("POST", `/v1/matches/${id}/quit`, { inTurn: true, baseRevision: 0, data: payload([[]]) }, a.token), MatchSnapshot);
    expect(q).toMatchObject({ revision: 1, isEnded: true });
    expect(q.participants.map((p) => p.outcome)).toEqual(["quit", "won"]);
  });
});

describe("out-of-turn requests", () => {
  it("delivers to the other player until its turn ends", async () => {
    const { a, b, id } = await started();
    const data = b64({ kind: "dice", whiteLevel: 1, baseRev: 0, by: "B" });
    const sent = await call("POST", `/v1/matches/${id}/requests`, { data }, b.token);
    expect(sent.status).toBe(202);
    const { id: rq } = (await sent.json()) as { id: string };
    expect((await load(a, id)).requests).toEqual([expect.objectContaining({ id: rq, from: b.id, data })]);
    expect((await load(b, id)).requests).toEqual([]);
    await ok(await write(a, id, "save-turn", 0, payload([[]])), MatchSnapshot);
    expect((await load(a, id)).requests).toHaveLength(1);
    const r = await roll(a, id, 0, 0);
    await ok(await write(a, id, "end-turn", 1, payload([[[r.die1, r.die2]]])), MatchSnapshot);
    expect((await load(a, id)).requests).toEqual([]);
  });
});

describe("shared dice slider and weighted rolls", () => {
  const values = [0.3, 0.32, 0.34, 0.9, 0.38, 0.4, 0.42, 0.44, 0.46, 0.48, 0.05, 0.52, 0.54, 0.56, 0.58, 0.6, 0.62, 0.64, 0.66, 0.68, 0.7];

  it("either player changes it; never over the other's unseen change", async () => {
    const { a, b, id } = await started();
    const dice = (p: Player, whiteLevel: number, baseRev: number) =>
      call("POST", `/v1/matches/${id}/dice`, { whiteLevel, baseRev }, p.token);
    expect(await ok(await dice(a, 2, 0), DiceHandicap)).toEqual({ whiteLevel: 2, rev: 1, by: "W" });
    // A again, quickly, on its old base: its own change doesn't block it.
    expect(await ok(await dice(a, 3, 0), DiceHandicap)).toEqual({ whiteLevel: 3, rev: 2, by: "W" });
    // B hadn't seen those: refused (reload), then accepted on the new base.
    await fails(await dice(b, -1, 0), 409, "stale_revision");
    expect(await ok(await dice(b, -1, 2), DiceHandicap)).toEqual({ whiteLevel: -1, rev: 3, by: "B" });
    expect((await load(a, id)).diceHandicap).toEqual({ whiteLevel: -1, rev: 3, by: "B" });
    // Same value again: no new rev.
    expect(await ok(await dice(b, -1, 3), DiceHandicap)).toEqual({ whiteLevel: -1, rev: 3, by: "B" });

    // Weighted now: the roller must send its 21 values; the record carries the bend.
    await fails(await call("POST", `/v1/matches/${id}/roll`, { gameIndex: 0, plyIndex: 0 }, a.token), 400, "bad_request", "rollValues");
    await fails(
      await call("POST", `/v1/matches/${id}/roll`, { gameIndex: 0, plyIndex: 0, rollValues: values.slice(1) }, a.token),
      400,
      "bad_request",
    );
    const r = await roll(a, id, 0, 0, values);
    expect(r.weighted).toBe(-1); // favours Black: A's (White's) roll gets the mirrored bend
    expect(r.beta).toBeLessThan(0);
  });

  it("a fair slider ignores the values", async () => {
    const { a, id } = await started();
    const r = await roll(a, id, 0, 0, values);
    expect(r.weighted).toBeUndefined();
    expect(r.beta).toBeUndefined();
  });

  it("draws with the room's random source (deterministic in a test)", async () => {
    const { a, id } = await started("plakoto_standard");
    await ok(await call("POST", `/v1/matches/${id}/dice`, { whiteLevel: 4, baseRev: 0 }, a.token), DiceHandicap);
    await runInDurableObject(env.MATCH_ROOM.getByName(id), async (room: MatchRoom) => {
      room.random = { uniform: () => 0.999, die: () => 2 };
    });
    const r = await roll(a, id, 0, 0, values);
    // u1 = u2 ≈ 1 → the last ordered outcome (6, 6) for any bend.
    expect([r.die1, r.die2, r.weighted]).toEqual([6, 6, 4]);
    expect(r.beta).toBeGreaterThan(0);
    await runInDurableObject(env.MATCH_ROOM.getByName(id), async (room: MatchRoom, state) => {
      const row = state.storage.sql.exec<{ roll_values: string }>("SELECT roll_values FROM rolls").one();
      expect(JSON.parse(row.roll_values)).toEqual(values);
      room.random = { uniform: () => 0, die: () => face(0.5) };
    });
  });
});

describe("lobby list", () => {
  it("lists newest first with paging and a state filter", async () => {
    const a = await player("Alice");
    const b = await player("Bob");
    const ids: string[] = [];
    // #301: one pending challenge per pair — three opponents here.
    const others = [b, await player("Sam"), await player("Alex")];
    for (const o of others) {
      const s = await ok(await call("POST", "/v1/matches", { variant: "fevga", targetWins: 1, opponentID: o.id }, a.token), MatchSnapshot, 201);
      ids.push(s.matchID);
      await new Promise((r) => setTimeout(r, 3));
    }
    await call("POST", `/v1/matches/${ids[0]}/decline`, undefined, b.token);
    const all = await ok(await call("GET", "/v1/matches", undefined, a.token), MatchListResponse);
    expect(all.matches.map((m) => m.matchID)).toEqual([ids[0], ids[2], ids[1]]);
    expect(all.matches[1]).toMatchObject({
      state: "yourTurn",
      opponent: { playerID: others[2]!.id, displayName: "Alex" },
      challenge: { status: "pending" },
    });
    expect(all.matches[0]!.challenge?.status).toBe("declined");
    const active = await ok(await call("GET", "/v1/matches?state=active", undefined, a.token), MatchListResponse);
    expect(active.matches.map((m) => m.matchID)).toEqual([ids[2], ids[1]]);
    const ended = await ok(await call("GET", "/v1/matches?state=ended", undefined, b.token), MatchListResponse);
    expect(ended.matches.map((m) => [m.matchID, m.state])).toEqual([[ids[0], "ended"]]);
    await fails(await call("GET", "/v1/matches?state=weird", undefined, a.token), 400, "bad_request", "state");
    await fails(await call("GET", "/v1/matches?cursor=nope", undefined, a.token), 400, "bad_request", "cursor");
  });
});

describe("WebSocket", () => {
  async function socket(p: Player, id: string, features?: string) {
    const res = await call("GET", `/v1/matches/${id}/socket`, undefined, p.token, {
      upgrade: "websocket", ...(features ? { "x-tavtav-features": features } : {}),
    });
    expect(res.status).toBe(101);
    const ws = res.webSocket!;
    const messages: ServerMessage[] = [];
    const closed: { code?: number } = {};
    ws.addEventListener("message", (e) => {
      messages.push(ServerMessage.parse(JSON.parse(e.data as string)));
    });
    ws.addEventListener("close", (e) => {
      closed.code = e.code;
    });
    ws.accept();
    return { ws, messages, closed };
  }

  const settle = () => new Promise((r) => setTimeout(r, 50));

  it("updates a waiting player's resignation availability when the other client connects", async () => {
    const { a, b, id } = await started();
    const waiting = await socket(b, id, "takeback,resign-out-of-turn");
    const mover = await socket(a, id, "takeback,resign-out-of-turn");
    await expect.poll(() => waiting.messages.some(m => m.type === "match" && m.match.canResignOutOfTurn === true))
      .toBe(true);
    waiting.ws.close();
    mover.ws.close();
  });

  it("says hello, pushes rolls, match events and requests (to the recipient only)", async () => {
    const { a, b, id } = await started();
    const sa = await socket(a, id);
    const sb = await socket(b, id);
    await settle();
    expect(sa.messages[0]).toMatchObject({ type: "hello", matchID: id, revision: 0 });

    await ok(await write(a, id, "save-turn", 0, payload([[]])), MatchSnapshot);
    const r = await roll(a, id, 0, 0);
    await ok(await write(a, id, "end-turn", 1, payload([[[r.die1, r.die2]]])), MatchSnapshot);
    await call("POST", `/v1/matches/${id}/requests`, { data: b64({ hi: 1 }) }, a.token);
    await ok(await call("POST", `/v1/matches/${id}/dice`, { whiteLevel: 1, baseRev: 0 }, b.token), DiceHandicap);
    await settle();

    const summary = (m: ServerMessage[]) =>
      m.map((x) => (x.type === "match" ? `match:${x.event}` : x.type));
    expect(summary(sb.messages)).toEqual(["hello", "match:turnSaved", "roll", "match:turnEnded", "request", "match:diceChanged"]);
    expect(summary(sa.messages)).toEqual(["hello", "match:turnSaved", "roll", "match:turnEnded", "match:diceChanged"]);
    const ended = sb.messages[3]!;
    expect(ended.type === "match" && ended.match.currentPlayerID).toBe(b.id);
    sa.ws.close(1000);
    sb.ws.close(1000);
  });

  it.each([1, 2])("supports a deciding game after %i draw(s) (#362)", async (draws) => {
    const variant = "plakoto_standard";
    const { a, b, id } = await started(variant);
    const previous = [
      ...Array.from({ length: draws }, () => ({ drawn: true, plies: [] })),
      { winnerRaw: "W", plies: [] },
      { winnerRaw: "B", plies: [] },
    ];
    const gameIndex = previous.length;
    const game = (...rolls: RollRecord[]) => payload([], {
      variant,
      games: [...previous, { plies: rolls.map(({ die1, die2 }) => ({ die1, die2, halfMoves: [] })) }],
    });
    await ok(await write(a, id, "save-turn", 0, game()), MatchSnapshot);
    await fails(await call("POST", `/v1/matches/${id}/roll`, { gameIndex: gameIndex + 2, plyIndex: 0 }, a.token),
      400, "bad_request", "plyIndex");
    const first = await roll(b, id, gameIndex, 0);
    expect(await roll(a, id, gameIndex, 0)).toEqual(first);
    expect((await load(b, id)).lastRoll).toEqual(first);
    const sa = await socket(a, id);
    const sb = await socket(b, id);
    const hand = { gameIndex, plyIndex: 0, seq: 1, slot: 1 };
    sa.ws.send(JSON.stringify({ type: "hand", hand }));
    await expect.poll(() => sb.messages.find((m) => m.type === "hand")).toMatchObject({ hand });
    sa.ws.close();
    sb.ws.close();
    await ok(await write(a, id, "end-turn", 1, game(first)), MatchSnapshot);
    const second = await roll(b, id, gameIndex, 1);
    await ok(await write(b, id, "end-match", 2, game(first, second), { outcome: "won" }), MatchSnapshot);
    const done = await load(a, id);
    expect(done).toMatchObject({ isEnded: true, rated: true, lastRoll: second });
    for (const player of done.participants) expect(player.ratingChange).toBeDefined();
  });

  it("relays the turn holder's hand to the opponent only, never stored (#280)", async () => {
    const { a, b, id } = await started();
    const sa = await socket(a, id);
    const sb = await socket(b, id);
    await settle();
    const hand = (seq: number, extra: Record<string, unknown> = {}) =>
      JSON.stringify({ type: "hand", hand: { gameIndex: 0, plyIndex: 0, seq, slot: 1, x: 0.5, y: 0.25, ...extra } });

    sa.ws.send(hand(1));
    await settle();
    const got = sb.messages.filter((m) => m.type === "hand");
    expect(got).toEqual([
      { type: "hand", matchID: id, playerID: a.id, hand: { gameIndex: 0, plyIndex: 0, seq: 1, slot: 1, x: 0.5, y: 0.25 } },
    ]);
    expect(sa.messages.some((m) => m.type === "hand")).toBe(false);

    // Not the turn holder, malformed, out of range or an unknown type: dropped quietly.
    sb.ws.send(hand(2));
    sa.ws.send(hand(3, { slot: 99 }));
    sa.ws.send(hand(4, { x: 1.5 }));
    sa.ws.send("not json");
    sa.ws.send(JSON.stringify({ type: "shout", text: "hi" }));
    await settle();
    expect(sa.messages.some((m) => m.type === "hand")).toBe(false);
    expect(sb.messages.filter((m) => m.type === "hand")).toHaveLength(1);

    // Nothing stored: the snapshot's revision is untouched.
    const snap = await ok(await call("GET", `/v1/matches/${id}`, undefined, b.token), MatchSnapshot);
    expect(snap.revision).toBe(0);
    sa.ws.close(1000);
    sb.ws.close(1000);
  });

  it("caps the hand rate but never drops an emptied or dropped hand (#280)", async () => {
    const { a, b, id } = await started();
    const sa = await socket(a, id);
    const sb = await socket(b, id);
    await settle();
    await runInDurableObject(env.MATCH_ROOM.getByName(id), async (room: MatchRoom) => {
      room.now = () => 1_000_000;   // every message at the same instant
    });
    const send = (seq: number, extra: Record<string, unknown> = {}) =>
      sa.ws.send(JSON.stringify({ type: "hand", hand: { gameIndex: 0, plyIndex: 0, seq, slot: 1, x: 0.5, y: 0.5, ...extra } }));
    send(1);
    send(2);
    send(3, { dropped: true });
    send(4, { slot: null, x: undefined, y: undefined });
    const seqs = () => sb.messages.flatMap((m) => (m.type === "hand" ? [m.hand.seq] : []));
    // Wait for the last one (emptied hands always pass), however slow the run is.
    for (let i = 0; i < 100 && !seqs().includes(4); i++) await settle();
    await settle();
    expect(seqs()).toEqual([1, 3, 4]);
    sa.ws.close(1000);
    sb.ws.close(1000);
  });

  it("drops hands once the match is over (#280)", async () => {
    const { a, b, id } = await started();
    const sb = await socket(b, id);
    const sa = await socket(a, id);
    await settle();
    await ok(await call("POST", `/v1/matches/${id}/quit`, { inTurn: false }, b.token), MatchSnapshot);
    await settle();
    sa.ws.send(JSON.stringify({ type: "hand", hand: { gameIndex: 0, plyIndex: 0, seq: 1, slot: 1 } }));
    await settle();
    expect(sb.messages.some((m) => m.type === "hand")).toBe(false);
  });

  it("refuses a non-participant with an error and close code 4403", async () => {
    const { id } = await started();
    const c = await player("Eve");
    const sc = await socket(c, id);
    await settle();
    expect(sc.messages).toEqual([{ type: "error", error: { code: "forbidden", message: "Not a participant." } }]);
    expect(sc.closed.code).toBe(4403);
  });

  it("closes a socket whose access token expired with 4401 on the next event", async () => {
    const { a, b, id } = await started();
    const sb = await socket(b, id);
    await settle();
    await runInDurableObject(env.MATCH_ROOM.getByName(id), async (room: MatchRoom, state) => {
      // This test advances the token clock past expiry while the turn stays active.
      const future = Date.now() + 2 * TURN_TIMEOUT_MS;
      state.storage.sql.exec("UPDATE match SET turn_deadline = ?", future + TURN_TIMEOUT_MS);
      room.now = () => future;
    });
    await ok(await write(a, id, "save-turn", 0, payload([[]])), MatchSnapshot);
    await settle();
    expect(sb.messages.map((m) => m.type)).toEqual(["hello", "error"]);
    expect(sb.closed.code).toBe(4401);
  });

  it("needs an upgrade header and a token", async () => {
    const { a, id } = await started();
    await fails(await call("GET", `/v1/matches/${id}/socket`, undefined, a.token), 400, "bad_request");
    await fails(await call("GET", `/v1/matches/${id}/socket`, undefined, undefined, { upgrade: "websocket" }), 401, "unauthorized");
  });
});

describe("account deletion", () => {
  it("ends running matches as the deleted player's quit and anonymises them", async () => {
    const { a, b, id } = await started();
    expect((await call("DELETE", "/v1/account", undefined, b.token)).status).toBe(204);
    const snap = await load(a, id);
    expect(snap.isEnded).toBe(true);
    expect(snap.participants[1]).toMatchObject({ playerID: b.id, displayName: null, outcome: "quit" });
    expect(snap.participants[0]!.outcome).toBe("won");
    // The deleted player's still-valid access token is refused by the room.
    await fails(await call("GET", `/v1/matches/${id}`, undefined, b.token), 401, "unauthorized");
    await fails(await call("POST", "/v1/matches", { variant: "plakoto", targetWins: 1 }, b.token), 401, "unauthorized");
    const list = await ok(await call("GET", "/v1/matches", undefined, a.token), MatchListResponse);
    expect(list.matches.find((m) => m.matchID === id)).toMatchObject({
      state: "ended",
      outcome: "won",
      opponent: { playerID: b.id, displayName: null },
    });
  });
});
