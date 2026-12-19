# CloverCheck 1.3.0

CloverCheck helps moderators run manual checks. It isolates the conversation, restricts gameplay during a check and records the outcome in SQLite. A moderator decides whether a player cheated.

## Installation and upgrades

Use **one** `CloverCheck-1.3.0.jar` on Minecraft **26.2, 26.3 or 26.4** with **Java 25**. The plugin compiles against the oldest supported Paper API and declares `api-version: '26.2'`. The CI matrix uses the following server builds.

| Minecraft | Paper | Fabric + [Cardboard](https://github.com/slyphmp4/Cardboard/releases) | Purpur |
| --- | --- | --- | --- |
| 26.2 | 135 stable | 26.2.27 | — |
| 26.3 | 277 stable | 26.3.1 | — |
| 26.4 | 71 alpha | 26.4.1 | 2667 |

The Paper 26.4 check uses the exact 26.4 release line. Other patch versions and Folia are outside this matrix.

1. Stop the server and back up the entire `plugins/CloverCheck/` directory, including the configured database.
2. Replace the old plugin JAR in `plugins/`. Keep the data directory. With Fabric, install the matching Cardboard and Fabric API builds in `mods/`.
3. Review the configured actions, especially `left` and `confessed`. Start the server and check `/check list` and `/check history <player>`.

Version 5 of `config.yml`, existing `messages.yml` and `chat.yml`, the SQLite schema, permissions and command aliases are retained. Missing message keys use the bundled defaults. Changes to the database path require a restart.

Checked players can rotate their camera while movement is restricted. Paper uses Adventure for chat and BossBars. On Cardboard the plugin uses Bukkit chat events, updates a single Bukkit BossBar per player and refreshes client-side Blindness. This keeps the countdown visible without recreating the bar each second.

## Commands

- `/check <player> [reason...]` or `/check start <player> [reason...]` - start a check
- `/check tp <player>` - teleport a moderator to a visible checked player when enabled
- `/check clean <player>` - finish as clean
- `/check cheats <player> [comment...]` - finish with cheats found
- `/check refuse <player> [comment...]` - finish as refused
- `/check cancel <player> [reason...]` - cancel
- `/check status [player]` - show current status and optional clickable staff controls
- `/check list` - list active checks
- `/check history <player>` - load persistent history
- `/check info <id>` - inspect a persisted session
- `/check confess` then `/check confess confirm` - checked-player confession flow
- `/check reload` - reload safe runtime configuration and messages

## Automatic punishment actions

CloverCheck executes configurable console commands for result-specific actions. By default, leaving an active check completes the session as `LEFT` and executes:

```yaml
actions:
  left:
    - "tempban %player% 7d Уход с проверки"
```

A confirmed confession completes the session as `CONFESSED` and executes:

```yaml
actions:
  confessed:
    - "tempban %player% 3d Читы, признался"
```

The default commands require a server plugin that provides `tempban`. If the installed punishment plugin uses another syntax, replace these lines with the required commands. Available placeholders are `%player%`, `%player_uuid%`, `%moderator%`, and `%session_id%`.

Leaving a check uses `quit.policy: EXECUTE_COMMANDS`. Config version 4 is automatically migrated to version 5 with new punishment defaults applied only when the old defaults are untouched. Customized punishment settings are preserved.

Confession remains a two-step flow to prevent accidental punishment: `/check confess` requests confirmation and `/check confess confirm` applies the `CONFESSED` result and its configured actions.

## Console start checks

Starting a new check from the server console or RCON is disabled by default in production. It can be enabled explicitly in `config.yml`:

```yaml
console:
  allow-start-checks: true
```

When disabled, console/RCON cannot start a check and start targets are not exposed through tab completion. Other console-safe administrative commands are unaffected. Existing configs that do not contain this option are treated as `false`.

## Persistence and actions

SQLite work runs on a dedicated executor. Completed records cannot be reopened by a delayed write. A pending result prevents starting another check on the same player. If a final write fails, CloverCheck logs the failure, suppresses the commands and retains the result for a final save attempt at shutdown.

Commands run on the server thread after the result has been stored. Changes to the relevant permissions, action list or policy can cancel pending actions. Use `%player_uuid%` where the punishment plugin supports UUIDs. Name-based substitutions require a standard Java player name and must agree with online identities. Command failures are logged and audited. Review the history and punishment plugin logs after an interrupted shutdown, as stored actions are never automatically replayed.

A check that has reached its deadline uses the timeout policy, including when a player disconnects at that point. The default is `MARK_AS_TIMEOUT`. Normal server shutdown does not count as leaving a check.

## Build and verification

```bash
./gradlew clean build
```

The Gradle 9.9.4 wrapper builds `build/libs/CloverCheck-1.3.0.jar`. The server supplies Paper/Bukkit, Adventure and SQLite JDBC. JUnit, Mockito and the explicit SQLite test driver are test dependencies only.

[Build](.github/workflows/build.yml) compiles and tests all three Paper APIs. Every server job downloads the same 26.2 artifact and verifies its checksum. Disposable servers test two boots, commands, session recovery and database integrity. Local clients on 26.3 and 26.4 also exercise the countdown, restricted commands, isolated chat, two-step confirmation, timeouts and departures. Harmless action markers replace the punishment commands on the test servers. A separate Paper 26.4 job upgrades the published 1.1.1 JAR in place.

Only a successful push build of the current `main` commit is eligible for [automatic release](.github/workflows/release.yml).
