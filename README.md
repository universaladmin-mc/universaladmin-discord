<img src="assets/icon.png" alt="UniversalAdmin Discord" width="96" align="right">

# UniversalAdmin Discord

[![Build](https://github.com/universaladmin-mc/universaladmin-discord/actions/workflows/build.yml/badge.svg)](https://github.com/universaladmin-mc/universaladmin-discord/actions/workflows/build.yml)
[![License](https://img.shields.io/badge/license-GPL--3.0-blue.svg)](LICENSE)
[![Release](https://img.shields.io/github/v/release/universaladmin-mc/universaladmin-discord?label=release)](https://github.com/universaladmin-mc/universaladmin-discord/releases/latest)

Punishments, reports and other admin actions of UniversalAdmin appear in a
Discord channel. As a bot the extension also connects the staff chat in both
directions and lets your team moderate from Discord.

An official extension for
[UniversalAdmin](https://github.com/universaladmin-mc/UniversalAdmin), the free
all-in-one admin plugin for Paper.

## What it does

There are two modes. A webhook is set up in two minutes, a bot can do more.

| | Webhook | Bot |
|---|---|---|
| Punishments, reports, restarts, maintenance and more in a channel | yes | yes |
| Staff chat in both directions | no | yes |
| `/ban`, `/mute`, `/kick`, `/warn`, `/punish`, `/history` and others from Discord | no | yes |
| New reports with **Claim**, **Resolve** and **Reject** | no | yes |
| What you need | a webhook URL | a bot token and a few ids |

- **Your Discord roles decide:** each role gets UniversalAdmin permissions. Who
  may mute but not ban can use `/mute` but not `/ban`.
- **Everything is logged:** what comes from Discord is in the audit log as
  `Discord:<name>`.
- **No pings:** `@everyone` in a reason or in the staff chat notifies nobody.

## Requirements

| | Supported versions |
|---|---|
| Paper | 1.21.7 - 1.21.11, 26.1.1 - 26.4.1 |
| Java | the one your Paper version needs (21 or newer) |
| UniversalAdmin | 1.2 or newer; from 1.9 on the messages are in the server's language |

The automated tests do not cover a whole session with a real bot account. Purpur
is built on Paper and can run it, too, but is not tested. Spigot, CraftBukkit
and Folia are not supported.

## Installation

1. Put `universaladmin-discord-<version>.jar` from the
   [releases](https://github.com/universaladmin-mc/universaladmin-discord/releases)
   next to UniversalAdmin into `plugins/`.
2. Restart the server. `/admin modules` lists the extension.

On the first start Paper downloads the Discord library (JDA, about 20 MB) once;
the server needs internet access for that.

UniversalAdmin 1.6 or newer looks for new versions of the extension along with
its own.

## Setup

**Webhook:** create one in Discord (Server Settings → Integrations → Webhooks),
paste its URL into `plugins/UniversalAdminDiscord/config.yml` as `webhook-url`,
then run `/admin discord reload` and `/admin discord test`.

**Bot:** the
[setup guide](https://universaladmin-mc.github.io/UniversalAdmin/extensions/discord/#bot-mode)
leads through the Discord Developer Portal, the ids and the roles.

## Commands

| Command | What it does |
|---|---|
| `/admin discord status` | Says whether the connection works, and what is wrong if not |
| `/admin discord test` | Posts a test message |
| `/admin discord reload` | Reads the `config.yml` again; the bot reconnects |

## Permissions

| Permission | Default | Allows |
|---|---|---|
| `universaladmin.discord.manage` | operators | `/admin discord` |

## Good to know

- Against your own team, members on Discord count as helpers. Give a role a
  [staff rank](https://universaladmin-mc.github.io/UniversalAdmin/user/team/#discord)
  such as `uarank.moderator` if it should count as more.
- In a network the bot runs on one server only. Staff chat and reports of all
  servers reach it; punishments from Discord count everywhere.
- The webhook URL and the bot token are never shown in the game or written to
  the log.

## Support

- Documentation:
  [UniversalAdmin Discord](https://universaladmin-mc.github.io/UniversalAdmin/extensions/discord/)
- Bugs and ideas:
  [issues of UniversalAdmin](https://github.com/universaladmin-mc/UniversalAdmin/issues),
  the one place for all extensions

## Building

```bash
./gradlew build   # build/libs/universaladmin-discord-<version>.jar
```

It compiles against the UniversalAdmin release named in `gradle.properties`
(from Modrinth's Maven repository); `-PuniversaladminJar=<path>` takes a jar you
built yourself instead. The build also checks the result against the oldest and
the newest supported version of Paper and UniversalAdmin.

For a release: raise `version` in `build.gradle.kts`, add a section to the
[changelog](CHANGELOG.md) and push the tag `v<version>`. The release workflow
publishes it.

## License

[GNU GPL v3.0 or later](LICENSE).
