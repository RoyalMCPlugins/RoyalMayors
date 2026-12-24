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

