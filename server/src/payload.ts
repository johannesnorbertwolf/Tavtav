// The server checks the opaque match payload's ply dice against the roll log. Take-back
// and resignation also edit the stored game logs without replaying their moves.

import { type Color, MAX_PAYLOAD_BYTES } from "./api";

/** Per game, each ply's `[die1, die2]`. */
export type PlyDice = [number, number][][];

export class PayloadError extends Error {
  constructor(
    message: string,
    readonly tooLarge = false,
  ) {
    super(message);
    this.name = "PayloadError";
  }
}

function decodeBase64(b64: string): Uint8Array {
  let bin: string;
  try {
    bin = atob(b64);
  } catch {
    throw new PayloadError("data is not base64.");
  }
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return bytes;
}

/** Decoded size check (the schema bounds only the base64 length). */
export function checkPayloadSize(b64: string): void {
  if (decodeBase64(b64).length > MAX_PAYLOAD_BYTES) throw new PayloadError("data is over 64 KiB.", true);
}

function decodePayload(b64: string): unknown {
  const bytes = decodeBase64(b64);
  try {
    return JSON.parse(new TextDecoder("utf-8", { fatal: true, ignoreBOM: false }).decode(bytes));
  } catch {
    throw new PayloadError("data is not a JSON match payload.");
  }
}

const isDie = (v: unknown): v is number => typeof v === "number" && Number.isInteger(v) && v >= 1 && v <= 6;

/** The plies' dice of a base64 `OnlineMatchPayload` (null data = no games). */
export function readPlyDice(b64: string | null): PlyDice {
  if (b64 === null) return [];
  const payload = decodePayload(b64);
  const games = (payload as { games?: unknown } | null)?.games;
  if (games === undefined) {
    // A v1 payload (flat `plies`) is one game; the server never sees one, but read it.
    const plies = (payload as { plies?: unknown } | null)?.plies;
    return plies === undefined ? [] : [readPlies(plies, 0)];
  }
  if (!Array.isArray(games)) throw new PayloadError("data.games is not a list.");
  return games.map((g, i) => readPlies((g as { plies?: unknown } | null)?.plies ?? [], i));
}

function readPlies(plies: unknown, game: number): [number, number][] {
  if (!Array.isArray(plies)) throw new PayloadError(`data.games[${game}].plies is not a list.`);
  return plies.map((ply, p) => {
    const d1 = (ply as { die1?: unknown } | null)?.die1;
    const d2 = (ply as { die2?: unknown } | null)?.die2;
    if (!isDie(d1) || !isDie(d2)) throw new PayloadError(`data.games[${game}].plies[${p}] has no valid dice.`);
    return [d1, d2];
  });
}

/** What `rewindLastPly` removed: the ply's game and index (its roll row stays). */
export interface Rewound {
  data: string;
  gameIndex: number;
  plyIndex: number;
}

function encodeBase64(text: string): string {
  const bytes = new TextEncoder().encode(text);
  let bin = "";
  for (let i = 0; i < bytes.length; i += 0x8000) bin += String.fromCharCode(...bytes.subarray(i, i + 0x8000));
  return btoa(bin);
}

/**
 * #317 take back: the payload without the last ply of its last game, everything else
 * (colours, dice slider, finished games, unknown keys) untouched and any `liveTurn`
 * dropped. `null` when there is nothing safe to take back: no game, the last game has no
 * ply yet, or it is over (a winner / draw / resignation: finishing a game also starts the
 * next one, which is never rewound).
 */
export function rewindLastPly(b64: string | null): Rewound | null {
  if (b64 === null) return null;
  let payload: Record<string, unknown>;
  try {
    payload = decodePayload(b64) as Record<string, unknown>;
  } catch {
    return null;
  }
  const games = payload?.games;
  if (!Array.isArray(games) || games.length === 0) return null;
  const gameIndex = games.length - 1;
  const game = games[gameIndex] as { plies?: unknown; winnerRaw?: unknown; drawn?: unknown; resigned?: unknown } | null;
  if (!game || !Array.isArray(game.plies) || game.plies.length === 0) return null;
  if (game.winnerRaw || game.drawn === true || game.resigned === true) return null;
  const plies = game.plies.slice(0, -1);
  game.plies = plies;
  delete payload.liveTurn;
  return { data: encodeBase64(JSON.stringify(payload)), gameIndex, plyIndex: plies.length };
}

interface MatchHeader {
  variant: string;
  targetWins: number;
  startingPlayer: Color;
  colorByPlayerID: Record<string, Color>;
  loserStarts: boolean;
}

function isObject(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === "object" && !Array.isArray(value);
}

/**
 * Older clients decode and re-encode game logs, potentially stripping fields they
 * don't know. Keep omitted extensions from storage and accept additive keys. Changes
 * to values present in both copies (including array lengths/order) are conflicts.
 */
function restoreFields(old: unknown, next: unknown, conflict: () => never): boolean {
  if (old === next) return false;
  let restored = false;
  if (Array.isArray(old) && Array.isArray(next)) {
    if (old.length !== next.length) conflict();
    old.forEach((value, i) => { if (restoreFields(value, next[i], conflict)) restored = true; });
  } else if (isObject(old) && isObject(next)) {
    for (const [key, value] of Object.entries(old)) {
      if (!Object.hasOwn(next, key)) {
        // Treat every JSON key as data, including "__proto__".
        Object.defineProperty(next, key, { value, enumerable: true, writable: true, configurable: true });
        restored = true;
      } else if (restoreFields(value, next[key], conflict)) restored = true;
    }
  } else conflict();
  return restored;
}

/** Validate only finished games. The current game and live preview remain editable. */
export function preserveCompletedGames(stored: string | null, incoming: string): string {
  if (stored === null || stored === incoming) return incoming;
  const previous = decodePayload(stored);
  if (!isObject(previous) || !Array.isArray(previous.games)) return incoming;
  const oldGames = previous.games;
  const payload = decodePayload(incoming);
  let restored = false;
  for (const [i, old] of oldGames.entries()) {
    if (!isObject(old)) continue;
    if (i === oldGames.length - 1 && old.winnerRaw == null && old.drawn !== true && old.resigned !== true) continue;
    const conflict = (): never => { throw new PayloadError(`Completed game ${i} must be preserved.`); };
    const games = isObject(payload) ? payload.games : undefined;
    if (!Array.isArray(games) || games.length < oldGames.length) return conflict();
    const next = games[i];
    if (!isObject(next) || !Array.isArray(next.plies)) return conflict();
    // Swift and Kotlin omit nil fields. An implicit single point and explicit
    // defaults mean the same thing; losing an actual result or changing its score does not.
    const defaults = { winnerRaw: null, points: 1, drawn: false, resigned: false };
    const oldFields = { ...old };
    for (const [key, fallback] of Object.entries(defaults)) {
      if ((old[key] ?? fallback) !== (next[key] ?? fallback)) conflict();
      delete oldFields[key];
    }
    if (Array.isArray(old.plies)) {
      if (old.plies.length !== next.plies.length) conflict();
      for (const [j, ply] of old.plies.entries()) {
        const submitted = next.plies[j];
        if (!isObject(ply) || !isObject(submitted)) return conflict();
        if (ply.die1 !== submitted.die1 || ply.die2 !== submitted.die2 ||
            JSON.stringify(ply.halfMoves) !== JSON.stringify(submitted.halfMoves)) conflict();
        // Omitted optional ply metadata is restored below. A client cannot add a
        // weighting or mark a manual move as automatic after the game is finished.
        if (submitted.weighted != null && (ply.weighted ?? 0) !== submitted.weighted) conflict();
        if (submitted.autoplayed != null && (ply.autoplayed ?? false) !== submitted.autoplayed) conflict();
      }
    }
    if (restoreFields(oldFields, next, conflict)) restored = true;
  }
  if (!restored) return incoming;
  const merged = encodeBase64(JSON.stringify(payload));
  checkPayloadSize(merged);
  return merged;
}

/** Close the named game in the stored log. Null means the game is no longer current. */
export function resignGame(
  b64: string | null,
  header: MatchHeader,
  gameIndex: number,
  winner: Color,
): { data: string; plyCount: number; nextStarter: Color | null } | null {
  const payload = b64 === null ? {} : decodePayload(b64);
  if (!isObject(payload)) throw new PayloadError("data is not a match payload object.");
  if (payload.schemaVersion != null && payload.schemaVersion !== 1 && payload.schemaVersion !== 2) {
    throw new PayloadError("Unsupported match payload version.");
  }

  // Swift decodes the v1 flat ply list and empty game lists as a single game.
  const stored = payload.games ?? [{ plies: payload.plies ?? [] }];
  if (!Array.isArray(stored)) throw new PayloadError("data.games is not a list.");
  const games: unknown[] = stored.length === 0 ? [{ plies: [] }] : stored;
  if (gameIndex !== games.length - 1) return null;
  const game = games[gameIndex];
  if (!isObject(game) || !Array.isArray(game.plies)) throw new PayloadError("Invalid current game log.");
  if (game.winnerRaw != null || game.drawn === true || game.resigned === true) return null;

  // MatchState scores points, including older winners that omit the optional points key.
  const score = { W: 0, B: 0 };
  for (const past of games.slice(0, gameIndex)) {
    if (!isObject(past) || !Array.isArray(past.plies)) throw new PayloadError("Invalid completed game log.");
    if (past.winnerRaw === "W" || past.winnerRaw === "B") {
      const points = past.points ?? 1;
      if (typeof points !== "number" || !Number.isSafeInteger(points)) throw new PayloadError("Invalid game points.");
      score[past.winnerRaw] += Math.max(1, points);
    } else if (past.winnerRaw != null || past.drawn !== true) {
      throw new PayloadError("An earlier game is missing its result.");
    }
  }
  if (score.W >= header.targetWins || score.B >= header.targetWins) return null;
  game.winnerRaw = winner;
  game.resigned = true;
  delete game.points; // Swift GameLog omits points for a single-point win.
  delete game.drawn;

  let nextStarter: Color | null = null;
  if (score[winner] + 1 < header.targetWins) {
    const opposite = (color: Color): Color => color === "W" ? "B" : "W";
    nextStarter = header.loserStarts
      ? opposite(winner)
      : (gameIndex + 1) % 2 === 0 ? header.startingPlayer : opposite(header.startingPlayer);
    games.push({ plies: [] });
  }
  Object.assign(payload, header, { schemaVersion: 2, games });
  if (!header.loserStarts) delete payload.loserStarts;
  delete payload.plies;
  delete payload.liveTurn;
  let data = encodeBase64(JSON.stringify(payload));
  if (atob(data).length > MAX_PAYLOAD_BYTES) {
    // Both clients default these absent header keys. Keep schemaVersion, both
    // player IDs, game history and every extension, even at the boundary.
    if (header.targetWins === 1) delete payload.targetWins;
    if (header.variant === "plakoto") delete payload.variant;
    data = encodeBase64(JSON.stringify(payload));
    checkPayloadSize(data);
  }
  return { data, plyCount: game.plies.length, nextStarter };
}
