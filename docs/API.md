# Plugin ↔ Backend API contract

## Versioning (read first)
- Every plugin route lives under **`/api/plugin/v1/`**. v1 is a promise to every installed
  plugin: it only changes backward-compatibly (add optional request fields, add response fields,
  add routes). Anything breaking is a new version (`/api/plugin/v2/...`) mounted beside v1.
- Every request sends **`X-Plugin-Version: <major.minor.patch>`** (plugin: `GrottoApiClient
  .PLUGIN_VERSION`). Missing/malformed → 400. Older than the server's `minimumPluginVersion`
  (`apps/web/config/plugin.ts`, currently **1.0.0**) → **426** `{ error, minimumVersion }`; the
  plugin pauses its outbox/progress (keeps the data) and tells the member to update.
- Plugin routes are **token-only**: middleware rejects `/api/plugin/**` without a bearer token and
  never reads a session there; site routes never accept tokens. Two auth primitives, never both.
  The one exception is `/api/plugin/v1/public/**`: no auth at all, public data only, rate limited
  per address.

Backend lives in `apps/web/app/api/plugin/v1/` in the `irons-grotto-1` repo (shared helpers in `../utils/`). Keep this file in sync with both
sides; the plugin's DTOs are in `src/main/java/com/ironsgrotto/api/model/`.

## Auth (every request)
| Header | Value |
|---|---|
| `Authorization` | `Bearer igp_…` — generated at `/plugin` on the website (Discord sign-in only; clan membership **not** required) |
| `X-Account-Hash` | RuneLite `client.getAccountHash()` as decimal text (signed 64-bit) |
| `X-Player-Name` | Local player name (NBSP → space) |
| `X-Plugin-Version` | Plugin release, `major.minor.patch` — required |

Server (`authenticatePluginRequest`): token live → per-token rate limit (120/min) → token bound
to this account (or unbound) → account link → bind an unbound token. Refused (403) if:
- the token is bound to a different account hash — code `token_account_mismatch`. **One token,
  one account**: the first account to use a token owns it (`plugin_tokens.account_hash`);
- a clan player with that RSN belongs to another Discord user, or the account hash is already
  linked to another Discord user — code `account_not_yours`.

Otherwise linked; `playerName` is null for non-members.

Envelope: `{ "success": true, "data": … }` or `{ "success": false, "error": "…", "code"?: "…" }`.
`code` is set only where the plugin acts on it: on `token_account_mismatch` or
`account_not_yours` it deletes the token it holds for that account and asks for a new one.

Getting a token: with no token for the logged-in account, the panel asks
`GET /public/registration` (below). Registered → "Get a token" opens `<Server URL>/plugin?name=<rsn>`,
which makes a token named after the account on arrival (a name in use gets a number, "EclipseGoon
2"; a reload makes another and leaves the first working). A token that goes unused for 24 hours
stops working (401); at 10 live tokens the oldest unused one makes room. Not registered, and `pluginOnboarding` → "Join Irons
Grotto" opens `/join`, which makes the token. Not registered without it (the site's
`IS_GROTTO_PLUGIN_ENABLED` is off, so `/join` has no plugin steps) → "Get a token" as above.

## `GET /api/plugin/v1/public/registration?rsn=<name>`
**Public**: no token, no account headers; `X-Plugin-Version` still required (400/426 as above).
30 requests/min per address (429 + `Retry-After`). Response `data`:
`{ "registered": boolean, "pluginOnboarding": boolean, "links": { "about", "dashboard", "discord" } }`
(`links` since 1.1.0: fixed site URLs for the panel's About the clan and Discord buttons before
there is a token). `registered` is true when a `players` row
has that name (case-insensitive, active or not). `pluginOnboarding` is the site's
`IS_GROTTO_PLUGIN_ENABLED`: whether `/join` has the plugin steps and makes a token. Missing (older
server) reads as true.

Plugin storage: tokens live per game account, per machine, in
`~/.runelite/plugin-data/irons-grotto/tokens.json` (`TokenStore`), looked up by account hash, so a
token is never sent for another account (e.g. a friend on the same client). Each machine has its
own token. Up to 1.1.0 they were kept in RuneLite's synced RS-profile config, where a token pasted on one
machine replaced or wiped another's; a newer plugin copies that old token once and never writes it.
Status: 400 bad headers/body · 401 token · 403 ownership · 426 plugin too old · 429 rate limit (`Retry-After`) · 5xx.

## `GET /api/plugin/v1/me`
```json
{ "rsn": "Iron Dude",
  "member": { "playerName", "rank", "points", "accountType", "staffRole",
              "currentRankThreshold", "nextRank", "nextRankThreshold" } | null,
  "joinUrl": "https://ironsgrotto.xyz/join" | null,
  "policy": { "panelRefreshSeconds": 300 },
  "pluginOnboarding": true,
  "links": { "about": "…/about", "dashboard": "…/dashboard", "discord": "https://discord.gg/…" },
  "motd": { "id": "…", "message": "…", "source": "clan|event" } | null }
```
Since 1.1.0 (both optional; an older server sends neither):
- `links`: where the panel's bottom buttons go (Dashboard for members, About the clan otherwise,
  Discord). Sent so they change without a release.
- `motd`: the message of the day: an approved one in its window (`source: clan`), else a line about
  the running or next SOTW/BOTW (`event`), else null. The plugin shows it in chat once per login
  per account. Plain text, at most 200 characters; tags are stripped on both sides. Staff manage
  it in `/admin?pane=motd`; Claude drafts the next three empty days daily at 5pm New York, and a
  draft is never shown until staff approve it.
`pluginOnboarding` as in `/public/registration`: with it, a linked non-member's `joinUrl` is labelled
"Continue" (they're partway through the plugin steps); without, "Join Irons Grotto".
Policy source: `apps/web/config/plugin.ts`.

## `GET /api/plugin/v1/clan-events[?standings=N]`
Same shape as `fetchClanEventStatus` (`app/data-sources/fetch-clan-event-status.ts`).
`standings` (1–25, since 1.1.0) asks for more rows, for the overlay; without it the server sends
five, because 1.0.0 panels draw every standing they are sent.
`{ active: { id, type, typeLabel, name, metricName, icon, startsAt, endsAt, participantCount,
standings: [{ position, playerName, gained }] (top 5), standingsUnavailable } | null,
next: { …summary } | null }`

## `GET /api/plugin/v1/member-card?player=NAME`
What `!rank`, `!wins`, `!showcase` and `!rarest` show. The viewer's client looks up the sender, so this takes a
name, not the token's account. `data` is null unless `NAME` is an active member. `{ playerName, rank,
rankLabel, points, nextRankThreshold|null, leaderboardPosition|null, wins, showcase: [{ name, itemId }],
rarest: [{ name, itemId }] }`. `rank` is the rank
id (it names the icon), `rankLabel` is what members call it. `nextRankThreshold` is null at the top
of the ladder and for mains. `leaderboardPosition` is the member's place by points among ranked
members, sent only for the top 25. `rarest` is the member's five rarest logged items by the wiki's
collection log completion rates (share of WikiSync players who have it), rarest first. `showcase` is
the items they picked with `PUT /showcase`, or `rarest` if they never picked.

## `GET /api/plugin/v1/showcase`, `PUT /api/plugin/v1/showcase` (1.5.0)
The member's own showcase. `PUT` takes `{ itemIds: [int] }`: up to five items from their collection
log, in order; an empty list goes back to their rarest. Both answer `{ isPicked, items: [{ name,
itemId }] }`. 400 with a message for the member if there are too many or one is not in their log.

## `GET /api/plugin/v1/event-winners`
The last five finished SOTW/BOTW won by someone still in the clan (an active player record),
newest first. A win by someone who has left is skipped, not blanked. `data`:
`[{ eventId, type: sotw|botw, metricName, metricShortName, endsAt, playerName, gained }]`. `gained`
is XP for a skill week and kills for a boss week. `metricShortName` is what members call the skill
or boss (`RC`, `PNM`), or `metricName` when it has no abbreviation; older servers leave it out.

## `GET /api/plugin/v1/broadcasts?seen=ISO`
Checked every `policy.broadcastPollSeconds` (`/me`, 60 by default). `data` is `{ message, sendsAt,
eventEndsAt|null }` or null, and only ever the newest broadcast that is due and unexpired, so a
member back after two weeks gets one line. `seen` is the `sendsAt` of the last one shown; the server
keeps it as the account's cursor, which is the only record of views. `{end}` in `message` is
`eventEndsAt`, for the plugin to fill in with the member's own time.

## `GET /api/plugin/v1/calendar`
What `!events` shows: at most four entries, soonest first. `data`: `[{ title, status:
live|upcoming|expected, startsAt, endsAt }]`. `expected` is a SOTW or BOTW week nobody has booked yet.

## `POST /api/plugin/v1/events`
Request (≤ 50 events, all for the header account):
```json
{ "events": [ { "id": "<uuid, client-generated>", "type": "loot|collection_log_item|boss_kc|pet",
                "occurredAt": "2026-09-24T12:00:00Z", "payload": { … }, "test": false } ] }
```
`test` is optional and still accepted; the plugin no longer sends it (its developer tools were
removed).
Payloads (`apps/web/app/schemas/plugin-ledger.ts`):
- `loot`: `{ source, sourceType (NPC|PLAYER|EVENT|PICKPOCKET|UNKNOWN), combatLevel?, items:[{id,name,quantity,price}], totalValue }`
  — totalValue recomputed server-side.
- `collection_log_item`: `{ itemName, itemId? }`
- `boss_kc`: `{ boss, kc }` (boss as named in the game's kill count message)
- `pet`: `{ variant: follower|backpack|duplicate, message }`

Response `data`:
```json
{ "accepted": ["<id>", …],          // stored or already stored (idempotent on id)
  "rejected": { "<id>": "reason" },  // permanent: unknown type, bad payload, >7d old, >5min future
  "messages": ["Drop recorded: …"] } // only for newly inserted events; "[Test] " prefix for test events
```
Ids in neither list are retried. Client behaviour: 5xx/429/network → backoff (5s → 5min);
401/403 → pause until token changes; other 4xx → drop batch.

Server flags (never refusals): `kc_not_increasing` (≤ a KC this account already reported for that
boss, test events excluded), `delayed` (arrived > 1h after `occurredAt`), `test` (dev tools).

**Ignored loot (since 2026-10-01):** a `loot` event with `sourceType: EVENT` and a source matching
`^\S+ salvage$` (sailing salvage, as the Loot Tracker names it) is answered as `accepted` and
never stored. No message is sent for it. The plugin also stops queueing it from 1.1.0. Rule:
`ignoredLootSources` in `apps/web/app/schemas/plugin-ledger.ts`.

**NPC loot (1.1.0):** the plugin records NPC loot from RuneLite's `ServerNpcLoot` (the game's own
loot reports), not `NpcLootReceived`. That covers loot that never touches the ground (the Maggot
King). See AGENTS.md.

## `GET /api/plugin/v1/top-loot` (1.1.0)
The clan's ten most valuable drops whose events reached the server in the last 24 hours (server
clock, `received_at`): active members only, no test events, no ignored loot. `data`:
`[{ id, playerName, source, totalValue, occurredAt, items: [{ id, name, quantity, price }] }]`,
biggest drop first, each drop's items biggest stack value first.

## `GET /api/plugin/v1/news` (1.1.0)
Clan news, newest first, 15 lines: `[{ kind: joined|rank_up|item|accomplishment, playerName,
text, at }]`. `text` is what follows the name ("joined the clan", "ranked up to Captain", an item
name, an accomplishment label). One sync's burst of log items is one line ("X and 9 more").

## `GET /api/plugin/v1/upgrade-path` (1.1.0)
The member's next unlocks; `data` is null for an account that is not a ranked member (and for
mains). `{ ranks: { previous|null, current, next|null }, cohortSize, items: [{ name, image, itemId|null, owners,
share, points }] }`: the notable items most common among active ranked members whose points fall
in the rank below the member's, their own or the next one (the rank below since 1.3.0, so the
list also catches staples they skipped; `previous` names it), that the member lacks. Most common first, more points first
on a tie, eight at most, empty with fewer than five members to compare with. A band's ownership is
cached for an hour; the member's own items are read fresh. Items the member hid (below) are left
out before the cut, so the list stays full.

## `POST /api/plugin/v1/upgrade-path/hidden` (1.3.0)
`{ "item": "<name>" }`, named as `/upgrade-path` sent it: takes the item off the member's next
unlocks for good (`hidden_upgrade_items`; nothing un-hides one). `{ success: true }`, also when it
was already hidden. 400 for anything that is not a notable item, 403 for an account that is not a
clan member. The panel drops the row at once; a failed save (or a 404 from an older server) brings
it back on the next refresh.

## `PUT /api/plugin/v1/character` (1.4.0)
The member's character for their profile, sent only when they press the crest button on the
equipment tab with "Send my character" on (off by default). Replaces the one before it.
```json
{ "model": "<GLB, base64>", "pet": "<GLB, base64>",
  "equipment": [{ "slot": "head|cape|amulet|ammo|weapon|body|shield|legs|gloves|boots|ring", "id", "name" }] }
```
`pet` is left out when none is out. Each model is at most 512 KB before base64 (real ones run 30 to
130 KB) and has to be what `GlbWriter` writes: the server reads it before storing it and answers 400
if it can't. `data`: `{ version }`. 403 for an account that is not a clan member, 429 past six a
minute. A 404 is an older server.

## Rate limits
Token requests: 120/min per token, counted in memory per server instance (no network call). The
public registration lookup: 30/min per address in Redis, failing open after 1s.

## Consumer query layer (backend only)
`lib/db/plugin-ledger-operations.ts` → `getLedgerEvents({ from, to, playerNames?, accountHashes?,
types?, itemIds?, itemNames?, sources?, bosses?, includeTest?, limit? })`. Test events excluded
unless `includeTest`. Matches on `occurred_at`.

Screenshots: none. The upload route and the drops-channel post were removed (2026-09-26); they
come back as part of bingo support.

## `PUT /api/plugin/v1/progress`
Any subset of (schema: `apps/web/app/schemas/plugin-progress.ts`):
```json
{ "skills": { "totalLevel", "totalXp", "skills": { "Attack": { "level", "xp" } } },
  "collectionLog": { "obtained?", "total?", "items?": [{ "id", "name", "quantity" }], "complete?" },
  "combatAchievements": { "points", "tier": "None|Easy|…|Grandmaster" },
  "diaries": { "Ardougne": "None|Easy|Medium|Hard|Elite", … },
  "quests": { "questPoints", "completed": ["Cook's Assistant", …] },
  "clues": { "Hard": 12 },
  "settings": { "collectionLogChat": true, "lootTracker": true },
  "accountType": "main|ironman|ultimate_ironman|hardcore_ironman|group_ironman|hardcore_group_ironman|unranked_group_ironman" }
```
`accountType` is the game mode from the game's ironman varbit (1777), sent with the login and
logout readings (from 1.1.4; earlier clients also sent it whenever the varbit changed, which
includes the 0 it reads for a moment on a world hop). Stored as the `account_type` snapshot. For a
member it is applied once confirmed: an unresolved mode is filled in at once, but a change is held
as pending and applied only when a reading at least a day later agrees, so a glitch is cleared by
the true reading that follows it. It is not upwards-only (a hardcore dies, an ironman de-irons; a
group name is kept while the mode stays a group mode) and is marked source `plugin` under
`account_type`, so the Temple refresh leaves it alone for 30 days. On the plugin branch of `/join` it settles the game mode
without asking the member.
`settings` is not progress: the client settings tracking depends on (the game's new collection log
item chat message; RuneLite's Loot Tracker plugin). Stored as the account's `settings` snapshot for
onboarding, never applied. Partial kinds are merged into the stored snapshot: a counters-only
`collectionLog` keeps the stored item list, a single item joins it, a `complete` list replaces it;
`clues` tiers merge.
Always stored as the account's latest snapshot. Members: merged upwards-only into the ranking
record, rescored, category marked source `plugin`. Response `data`:
`{ member, applied: [categories, plus "account_type" when the mode changed], newCollectionLogItems, points, rank }`.
`newCollectionLogItems` names the scored collection log items (notable items and pets) the upload
added to the member's record; empty when nothing was new. Members only; absent for a prospect.
Plugin-owned categories (synced ≤ 30 days) are not overwritten by the Temple/WikiSync refresh.
