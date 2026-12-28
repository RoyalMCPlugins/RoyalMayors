## 2026.52.2 - 2026-12-27

### Before you update
- Nothing to do. No settings or saved data change.

### Fixes
- `/mayoradmin modifiers` shows every modifier in the server-wide line, also the contest ones (`contest_frequency`, `contest_medals`, `contest_brackets`) and any other that an active perk uses.
- `menu.extra-commands` never did anything and is no longer read.

## 2026.52.1 - 2026-12-25

### Before you update
- Back up `plugins/RoyalMayors/` first. The database gets two new tables.
- Five perk files are replaced if you never edited them: `bounty`, `harvest_season`, `jesters_luck`, `prospect` and `wild_card`. Your old copy is kept as `<name>.yml.old`. If you go back to 2026.52.0, put the old `wild_card.yml` back too, because that version can't read daily bonuses.
- **If you edited one of the four drop perks,** add `fractional: true` under the `args` of each `multiply_drops` effect by hand. The log warns once about each file that misses it.
- An edited `wild_card.yml` stays as it is. To get the daily bonuses, copy the `daily:` section from the file in the jar.
- **On by default:** a boss bar shows the time left to vote during the last hour of an election. `announcements.boss-bar: 0` turns it off.
- New settings are added to your `config.yml` by themselves.

### Features
- Rewards for voting: `ballot.rewards` is a list of console commands, run once per player and election. Empty by default.
- `/mayor history` shows every candidate's result, for elections counted from this version on. It follows `ballot.show-results`, and stays hidden when fewer than `ballot.hide-results-below` (5) players voted.
- `/mayoradmin preview` lists who can stand in the next election, with which perks, and why anything is left out.
- The Wild Card perk gives a different bonus each day. Your own perks can do the same with a `daily:` section.
- New placeholders for the skins of the mayor, minister and candidates, perk descriptions, candidates' perks and the last election result.
- An optional limit on how many accounts of one person can vote: `eligibility.econguard.ballots-per-person`, off by default (0). It needs EconGuard 2026.52.1 with `linked-accounts` turned on. People in one home share a connection and count as one person.

### Fixes
- Drop perks give the bonus they promise. Before, it was rounded to a whole number: small bonuses gave nothing, and Jester's Luck gave more than its 50%, so it gives less now.
- libreforge leaves full blocks such as wool and pumpkins out of drop bonuses. To include them, list them under `effects.multiply_drops.whitelist` in `plugins/libreforge/config.yml`. That list applies to every plugin that uses libreforge.
- Perks whose plugins are missing are left out, without errors in the log. They load by themselves when the plugin is there.
- The default MySQL settings can log in on MySQL 8. An unchanged old `useSSL=false` line works too. If you wrote your own line and the login is refused, add `allowPublicKeyRetrieval=true` to it.

### Not tested
- The two EcoJobs perks, Trade Winds and Career Day.
- MariaDB (only MySQL 8.4).

## 2026.52.0 - 2026-12-24

### Before you update
- Back up `plugins/RoyalMayors/` first.
- Perk files you never edited are replaced with the fixed ones, and the old copy is kept as `<name>.yml.old`. Files you did edit stay as they are. The log warns once about an edited file that misses an important fix, so check it.
- An edited `low_fees.yml` does not get the sale tax part. Add `auction_tax` to it by hand.
- A `storage.type` other than sqlite, mysql or mariadb now stops the plugin.
- New perks are copied into `perks/` once, but candidates are not changed. Add `contest_season` and `prize_pool` to a candidate's `perks:` list to use them.

### Features
- Contest perks for RoyalContests: Contest Season and Prize Pool. The low fees perk covers the RoyalAuctions sale tax.
- Players who were away see the last election's result once when they join.
- Perks can ask for at least one of several plugins (`requires-any-plugins`) or exclude some (`conflicts-plugins`), so only perks that do something on your server are drawn.

### Fixes
- Elections close by themselves, also after eco reloads the plugin.
- Players can vote in the first election on a new server.
- Empty elections no longer pile up, a staff skip delays only the next one, and a pause gives the voting time back.
- Every result is announced.
- Extra-drop perks apply only to the blocks they are meant for.
- The limit on votes per address works from the start of an election.

## 2026.50.0 - 2026-12-11

### Features
- seasonal mayor elections with server-wide perks (`3bdaa2d`)

### Fixes
- second live-test round (`29c900a`)
- issues found in the live test (`ceefde4`)
- tighten election locking, address cap and calendar after review (`500b176`)

