// Administrator-only staging fixture. No HTTP handler or production mode.
// The emulator generates and keeps the one-use invitation in Android Keystore.
// The ordinary refresh endpoint rotates it on first use and issues the session.
import { execFileSync } from "node:child_process";
import { createHash, randomBytes } from "node:crypto";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import ts from "typescript";

const root = fileURLToPath(new URL("../", import.meta.url));
const { config, error } = ts.parseConfigFileTextToJson("wrangler.jsonc", readFileSync(root + "wrangler.jsonc", "utf8"));
const s = config?.env?.staging;
const database = s?.d1_databases?.find(db => db.binding === "DB");
if (error || s?.vars?.ENVIRONMENT !== "staging" || database?.database_name !== "tavtav-staging" ||
    !database.database_id || config.env.production.d1_databases.some(db => db.database_id === database.database_id)) {
  throw Error("Expected an isolated staging database");
}

const digest = process.env.INVITATION_DIGEST;
if (!digest || !/^[0-9a-f]{64}$/.test(digest)) throw Error("Expected a lowercase SHA-256 digest");
// A repeated dispatch must collide on the account primary key. Never look up,
// replace or grant access to any existing account, including provider accounts.
const player = "acc_" + createHash("sha256").update("staging-android:").update(digest).digest("base64url").slice(0, 16);
const name = "Android Test " + digest.slice(-6).toUpperCase();
const session = "ses_" + randomBytes(16).toString("base64url");
const now = Date.now();
const sql = `
  INSERT INTO accounts (id, display_name, name_key, created_at, last_seen_at)
    VALUES ('${player}', '${name}', '${name.toLowerCase()}', ${now}, ${now});
  INSERT INTO sessions (id, account_id, refresh_hash, created_at, refreshed_at, expires_at)
    VALUES ('${session}', '${player}', '${digest}', ${now}, ${now}, ${now + 600000});`;
if (process.argv[2] === "--print-sql") {
  console.log(sql);
} else {
  if (process.env.GITHUB_ACTIONS !== "true" || process.env.GITHUB_EVENT_NAME !== "workflow_dispatch") {
    throw Error("Use the staging-test-player manual job");
  }
  execFileSync(root + "node_modules/.bin/wrangler", [
    "d1", "execute", "tavtav-staging", "--env", "staging", "--remote", "--command", sql
  ], { cwd: root, stdio: "inherit" });
  console.log("Created " + name + " on staging");
}
