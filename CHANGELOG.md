# Changelog

Format follows [Keep a Changelog](https://keepachangelog.com/). Versions up
to 1.5.0 were released together with UniversalAdmin from its repository -
see [its changelog](https://github.com/universaladmin-mc/UniversalAdmin/blob/main/CHANGELOG.md).

## [2.0.0] - 2026-12-29

### Added

- Messages in the server's language: title, sentence and field names of
  every admin action, with the same texts as the audit log in game
  (UniversalAdmin 1.9 or newer; before that the titles stay English).
- `/admin discord status`, `test` and the console say what is wrong and what
  to do: a refused bot token, the missing Message Content Intent, a deleted
  webhook, channels the bot cannot see, rights it lacks there, role names
  where role ids belong. The invite link for a bot that is not on the server
  yet is printed too, and the bot starts as soon as it has joined.
- The bot tries again when Discord cannot be reached at the start - after 15
  seconds, then less and less often, at most every 5 minutes.
- Announcement channels and threads can be used for the log, the staff chat
  and the reports.
- The slash commands take the names of Bedrock players (`.Steve`).
- Report cards from before a restart are updated again.

### Changed

- UniversalAdmin 2.0 and newer installs this version on its own over 1.x if
  `update.auto-download` is on. Older ones only announce it: run
  `/admin update` once.
- Webhook messages that pile up go out together, up to ten per request, and
  wait as long as Discord's rate limit asks for - a mass ban no longer loses
  messages.
- The Message Content Intent is only needed when a staff chat channel is set.
- `{online}` in the bot's activity no longer counts vanished staff.
- The audit log names Discord members with their unique Discord name if they
  go by another one on the server: `Discord:Nick (nick41)`.
- Staff chat messages from Discord longer than 256 characters take several
  lines instead of being cut.
- `config.yml` with a mistake in it: a reload keeps the settings from before
  and says so, instead of falling back to the defaults and switching the bot
  off.
- Discord library (JDA) 6.8.0.
- Says which UniversalAdmin it needs (1.2 or newer) instead of failing with
  an older one.

### Fixed

- The console log no longer quotes the bot token or the webhook URL when the
  token contains a space or `config.yml` has a mistake in that line. If you
  posted such a log in public, reset the token.
- `/ban` and `/mute` from Discord without a duration read a reason like "7d
  old account" as the duration, so the ban ended after a week. The other way
  round, durations UniversalAdmin does not know (`1y`) became part of the
  reason of a permanent ban - they are refused now.
- Text from players could format messages: links hidden behind words
  (`[free ranks](https://...)`) worked in every message, webhook messages
  were not escaped at all.
- Long reasons with many special characters made the bot fail to post the
  message.
- `/admin discord reload` while the bot was still connecting left a second
  bot running that answered everything twice.
- `/admin discord reload` stopped the server for up to five seconds, and as
  `/ua discord reload` it never got an answer.
- After a wrong webhook URL or a deleted webhook, every admin action was
  still sent and logged as a warning.
- With language per player (UniversalAdmin 1.10), report cards mixed
  languages and could get a second status line.
- New reports of this server showed "Reported Steve: reason" instead of the
  reason.
- Webhook URLs with an API version (`/api/v10/webhooks/...`) are accepted;
  incomplete ones no longer count as set up.

## [1.6.0] - 2026-10-28

### Changed

- Its own repository in the `universaladmin-mc` organization, released on
  its own.
- UniversalAdmin's update check covers it (UniversalAdmin 1.6 or newer): new
  versions are announced and, with `update.auto-download`, downloaded on
  their own.
- New icon.
