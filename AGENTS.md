# AGENTS.md

Working knowledge for anyone (human or agent) changing this plugin. `CLAUDE.md` has the rules;
this file has the context and the things that were learned the hard way. Add to it when you learn
something a future session would otherwise rediscover.

## Orientation
- Two repos, one feature set. The plugin (this repo, Java 11) and the clan site's backend
  (`apps/web` in the `irons-grotto-1` repo, Next.js + Drizzle/Postgres). They talk over `/api/plugin/v1`;
  [`docs/API.md`](docs/API.md) is the contract. Change both sides together.
- Data ownership between plugin, TempleOSRS and WikiSync: [`docs/DATA_BOUNDARY.md`](docs/DATA_BOUNDARY.md). The owner's in-game
  checklist: [`docs/VALIDATION.md`](docs/VALIDATION.md).

## Invariants
- **A token speaks for exactly one game account.** The server binds a token to the first account
  hash that uses it (`plugin_tokens.account_hash`) and refuses others with
  `token_account_mismatch`. The plugin stores tokens per account (`api/TokenStore`), so it never
  sends one account's token for another, for example a friend on the same client.
- **Never lose member data.** Events sit in the durable outbox until the server accepts or
  permanently rejects them. 401/403/426 pause the outbox and keep everything. Only a malformed
  request (other 4xx) is dropped.
- **Record what the game said.** No event-specific logic in the plugin. Bingo rules and the like
  live on the server (`lib/ledger/ledger-rules.ts`).
- **Two auth primitives, never both on one route.** Plugin routes take only the bearer token.
  Site routes take only the Discord session. Onboarding status for `/join` is a site route. The
  exception is `/api/plugin/v1/public/**`: no auth, public data only, rate limited per address.
- **Progress only moves up.** The server merges plugin readings with `greatest()`. Levels, clue
  counts and log slots can't go down in game, so a lower reading is stale.

## RuneLite: storage
Checked against the client jar and a real `~/.runelite/profiles2`.
- **Global config** (`@ConfigItem`, `configManager.getConfiguration(group, key)`) lives in the
  active RuneLite settings profile (`profiles2/<name>-<id>.properties`). Every game account on that
  profile shares it. It syncs across machines only if the member signs in to a RuneLite account
  **and** turns on sync for that profile.
- **Per-account config** (`setRSProfileConfiguration`, or `getConfiguration(group, rsProfileKey,
  key)` for any account) lives in the internal `$rsprofile` profile, keyed by account hash and
  world type. That profile has `sync:true`, so it follows the game account to any machine signed in
  to the same RuneLite account. RuneLite creates an account's RS profile on its first login.
  `configManager.getRSProfiles()` maps account hash to profile key. Loot Tracker and Time
  Tracking keep their per-account data here.
- Per-account values do not appear in the settings panel. Collect them in the side panel.
- Nothing forces sync. Many members don't sign in to RuneLite, so design for local-only storage.
- **Secrets and per-machine state don't go in synced config.** Up to 1.1.0 the plugin kept plugin tokens in
  per-account config: a token pasted on one machine replaced, or wiped, the other machine's
  (2026-10-10). Tokens now live in `plugin-data/irons-grotto/tokens.json` (`api/TokenStore`).
- When inspecting someone's `profiles2`, print **key names only**. Values include secrets.

## RuneLite: game state and events
- `client.getAccountHash()` is -1 and the local player's name is null on the tick the game
  reports `LOGGED_IN`. `AccountSession.poll()` retries each tick until both exist.
- Names use non-breaking spaces. Normalise to plain spaces (`AccountSession.sanitiseName`, and
  `normaliseRsn` on the server).
- Varbits and varps arrive a few ticks after login. Progress is first read at tick 8
  (`ProgressSync.FIRST_READ_TICK`).
- A world hop or reconnect clears the varbits to 0 and resends them, without passing the login
  screen. `ProgressSync` restarts its tick count on `HOPPING` / `CONNECTION_LOST` / `LOGGING_IN`
  (`ProgressRules.resetsVarbits`), so no reading or varbit listener sees the zeros. 1.1.3 didn't,
  and sent every hopping ironman as a main.
- Game state is gone by the time `LOGIN_SCREEN` fires. Anything sent at logout has to come from a
  reading taken earlier (`ProgressSync` caches one every ~100 ticks).
- `ClientShutdown.waitFor(future)` holds exit briefly for a final flush.
- `LootReceived` (raids, Barrows, clue caskets, other non-NPC loot) is posted **by the Loot
  Tracker plugin**, so it only arrives while that plugin is enabled. `ServerNpcLoot` and
  `PlayerLootReceived` come from the core client.
- **NPC loot is `ServerNpcLoot`, not `NpcLootReceived`.** The game reports every NPC drop through
  its loot-tracker script (7192, `loottracker_add_loot`), which `LootManager` turns into
  `ServerNpcLoot` on the next game tick. It covers loot that never touches the ground (the
  Maggot King, verified missing from 1.0.0's ledger) as well as ordinary drops. RuneLite's own
  Loot Tracker subscribes to nothing else for NPCs (checked against client 1.13.0 bytecode).
  `NpcLootReceived` (ground items under a dying NPC) still fires too: subscribing to both counts
  every ground drop twice.
- Pickpockets also go through script 7192. On the tick of "You pick …'s pocket" the server's NPC
  loot is the pickpocket, which the Loot Tracker records as `PICKPOCKET`; skip `ServerNpcLoot`
  on that tick (what the Loot Tracker does with `ignorePickpocketLoot`).
- New collection log slots are read from the game's chat message, which only appears if the game
  setting "new collection log item" includes chat: varbit `OPTION_COLLECTION_NEW_ITEM` (11959),
  bit 1 = chat, bit 2 = popup.
- The last obtained log item is varp `COLLECTION_OVERVIEW_LAST_ITEM0`. It can land a tick either
  side of the chat message, so match it against the message's name before trusting it.
- The full collection log: the log only draws the open page, so `CollectionLogSync` toggles the
  log's own search (draws every obtained item), collects script 4100's args (item id, quantity),
  then closes the search with script 2240. WikiSync and TempleOSRS use the same calls. **Only on the
  member's click**: the crest button `CollectionLogButton` adds right of the log's search button
  (left of the title; the right-hand row is WikiSync's and Temple's, and a third there covers the
  title). The crest is a custom sprite (`SpriteManager.addSpriteOverrides`, id -24801). WikiSync
  and Temple `deleteAllChildren` on the log's setup script (7797), so ours is added after theirs
  (`@Subscribe(priority = -1)`) and only ever deletes widgets when all of them are ours.
  Turning Temple off runs its cleanup, which deletes every widget on the log (ours too), so
  `CollectionLogButton` checks each tick while the log is open and puts itself back.
- `Player.getModel()` is the character in its current pose, so `CharacterSync` waits for the idle pose.
  Characters have no depth buffer: faces are painted by priority, then depth. The GLB carries each
  face's priority (`_PRIORITY`) and the site paints in the same order (`lib/character/sort-faces.ts`).
- Prefer `net.runelite.api.gameval.*` (`VarbitID`, `VarPlayerID`, `InterfaceID`) over the
  deprecated `Varbits`/`VarPlayer`. Game ids RuneLite doesn't name go in `progress/GameIds.java`.
- A varbit named `*_DONE` or `*_COMPLETE` is not always 0/1. Karamja's Easy/Medium/Hard
  (`ATJUN_*_DONE`) read 1 once started and 2 when done; up to 1.2.0 the plugin counted 1 as done
  and over-credited a third of its users. Check how the game reads a varbit before trusting
  it: the client scripts (github.com/runelite/cs2-scripts, e.g. `[proc,area_task_complete]`).
- To confirm a constant or signature, read the jar Gradle resolved, don't guess:
  `unzip -o ~/.gradle/caches/.../runelite-api-<v>.jar 'net/runelite/api/gameval/VarbitID.class'
  && javap -constants ... | grep NAME`. For behaviour, `javap -c -p` on the client class
  (for example `ConfigManager`) shows which store a method reads.

## RuneLite: threads
- Never block the client thread. HTTP runs on the plugin's own `SyncExecutor`,
  not RuneLite's shared scheduled executor (one thread for every plugin).
- A scheduled task that throws is never run again. Catch `RuntimeException` in periodic work.
- Swing only on the EDT. `GrottoPanel` methods hop onto it themselves.

## Plugin Hub constraints
- Java 11, no reflection, no extra runtime dependencies beyond what the client ships (OkHttp,
  Gson, Guava, Lombok at compile time).
- The version is `build.gradle` `version` and `GrottoApiClient.PLUGIN_VERSION`. Nothing has
  shipped yet, so there is nothing to bump until the first Hub release. After that, bump both for
  every release. The server's `minimumPluginVersion` retires old releases with 426.
- `build=standard`: the Hub swaps in its own `build.gradle` (client + Lombok, no tests), so main
  code can't use anything else. `scripts/hub-check.sh` runs the Hub's packager on a pushed commit.
- **File I/O goes through `Filepath`** (Hub reviewer, 2026-09-29), not `java.nio.file.Files` or
  `java.io.File`. `Plugin.getPluginDirectory()` (needs `internalName` on `@PluginDescriptor`)
  returns `~/.runelite/plugin-data/<internalName>/`; `legacyDataDirectory` moves an old
  `~/.runelite/<dir>` there on first run if the new one doesn't exist. Tests build one with
  `Filepath.Unchecked.getRooted(tempDir)`.
- **Sending something new is opt-in**: a setting, off by default, with the reviewers' `warning`,
  checked in the API method that sends it. Don't edit the Hub manifest's `warning` for it
  (`docs/PLUGIN_HUB.md`).

## Local development
- Setup: Postgres 16 in Docker (`grotto`/`grotto`, :5432), then `yarn dev` in the backend's
  `apps/web` (https://localhost:3000), the dev relay and `scripts/dev-client.sh` (below).
- Backend scripts: scoring needs the Next runtime (a standalone `tsx` script can't call
  `scoreStoredPlayer`). DB-only scripts run with
  `npx tsx --conditions=react-server --tsconfig tsconfig.json`.
- Known gap: after an in-game rename, Temple refreshes fail for the old name until the member
  renames on the site, and nothing prompts them.
- **Never rebuild the jar a running client is using.** `scripts/dev-client.sh` stops the dev
  client, rebuilds `build/libs/irons-grotto-dev.jar` and starts it again; use it rather than
  doing the steps by hand.
- Java doesn't trust the Next dev server's HTTPS certificate. `node scripts/dev-relay.mjs` serves
  it as plain HTTP on :3001. Point Advanced, Server URL at it. The relay only proxies
  `/api/plugin/*` and redirects everything else to https://localhost:3000: a page proxied
  through :3001 breaks server actions (Next refuses an Origin that isn't the forwarded host).
- Jagex accounts in the dev client: `--insecure-write-credentials` via RuneLite `--configure`,
  launch once from the Jagex Launcher, then delete `~/.runelite/credentials.properties`.
- There are no developer tools in the plugin: test with real game events on a throwaway account.
  `scripts/reset-onboarding.sh <rsn>` wipes an account from the local stack to onboard it again.
- **Never use broad kill patterns** (`pkill -f cat` once took down Docker Desktop). Kill by PID.
  `pgrep -f <jar>` (even `"java.*<jar>"`) also matches the shell that launched it, so a kill
  gets two PIDs and fails, and a wait loop never ends. Match on process name:
  `ps -axo pid=,comm=,args=`, `comm` ending in `java` (as `dev-client.sh` does).
- Backend: `yarn dev` in the worktree's `apps/web`. Migrations: `npx drizzle-kit generate --name
  <slug>` then `npx drizzle-kit migrate` (pipe `< /dev/null`, as they can prompt). Typecheck:
  `npx tsc --noEmit -p tsconfig.app.json`. Tests: `npx jest <path>`.

## CI and announcements
- `.github/workflows/ci.yaml` runs `./gradlew build` on every PR and on main, and fails a PR
  whose description has no member-summary block.
- `.github/workflows/announce-merge.yaml` posts that block to the clan Discord when the PR
  merges (secret `DISCORD_RELEASE_WEBHOOK`). Direct pushes to main are never announced.

## Copy
Member-facing text (panel, chat, site, Discord) is terse and plain: no em dashes, no filler, and
status only when the member has to act. Hide empty sections rather than printing "nothing yet".
Code comments are not copy.
