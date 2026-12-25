# RoyalMayors

Seasonal mayor elections for Paper servers running eco. Players choose a mayor; the mayor's perks apply to
everyone for the whole term. The runner-up becomes minister and adds one perk. Every few elections a special
candidate joins the ballot with stronger, stranger perks.

Requires eco (libreforge is bundled). Works on its own, and reaches further when these are installed:
EcoSkills, EcoPets, EcoJobs, EcoCrates, EcoMinions, RoyalAuctions, RoyalBazaar, RoyalBank, RoyalSkyblock,
RoyalGarden, EconGuard, PlaceholderAPI.

## How an election runs

- One **cycle** is one term (default 14 days). Voting is open for the last part of it (default 7 days),
  so there is always a mayor in office while the next one is chosen.
- Times follow `calendar.time-zone`. Elections close on a grid that starts at `calendar.anchor`. Daylight
  saving never moves the closing hour.
- Each ballot draws up to 5 candidates by weight. The sitting mayor and minister sit the next one out.
  A candidate whose `requires-plugins` are missing is never drawn. With fewer than `min-candidates`, no
  election runs and the mayor stays on.
- **Perks grow.** Candidates who are not in office may gain a perk from their pool before each election
  (always, if they gained none last time). A winner starts again from one perk.
- Most ballots wins. A tie goes to the candidate earlier on the ballot (the order is shuffled at the draw).
  The runner-up becomes minister with one of their perks, shown on the ballot in advance. If a special
  comes first or second, there is no minister that term.
- One ballot per account, changeable until the election closes. Below `min-ballots`, the result is
  `extend` (the mayor stays) or `random`.
- If the server was off when an election closed, it is counted on the next start. A voting window that
  passed entirely while the server was off is skipped; the mayor stays until the next one.

## Ballot integrity

- Minimum playtime and account age (time since the network first saw the account), and optionally
  "first seen before this election opened".
- With EconGuard, accounts it calls young (or flagged, if you turn that on) cannot vote.
- With EconGuard and its `linked-accounts` turned on, `eligibility.econguard.ballots-per-person` limits how many accounts
  of one person can vote (`0`, the default, is off). EconGuard links accounts that were on the same connection in its last
  30 days. It stores a keyed hash of the address with the account and the time, never the address, and deletes it after
  those 30 days; RoyalMayors stores nothing extra. Family members and flatmates share a connection and count as one person, so set
  it to `2` or more if that matters to you, or give someone `royalmayors.bypass.eligibility`. If EconGuard is missing
  or does not answer in time, the vote is accepted.
- At most `max-ballots-per-address` accounts per connection. Addresses are never stored: a keyed hash
  (HMAC-SHA-256, key in `address-key.txt`, mixed with the election number) is kept with the ballot and
  deleted with old ballots. IPv6 is grouped by /64. Behind a proxy without IP forwarding the check turns
  itself off and says so in the console. Copy the same key file to every server of a network.
- Extra rules through placeholders: `"%ecoskills_total_level% >= 25"`.
- Casting and counting lock the same election row and use the database clock, so a ballot can never land
  after the count, and two servers cannot both pass the address cap.

## Candidates and perks

`candidates/<id>.yml`:

```yaml
name: "&aFinley the Farmer"
skin: ""                  # player name or a textures value
type: regular             # regular | special
description: ["&7Friend of every field and garden."]
perks: [harvest_season, green_thumb, garden_visitors, pest_control]
starting-perks: 1
requires-plugins: []
weight: 10
```

`perks/<id>.yml` uses plain libreforge effects:

```yaml
name: "&eHarvest Season"
icon: WHEAT
description: ["&7+25% crop drops."]
requires-plugins: []      # all of these must be installed (plugins or eco extensions such as RoyalGarden)
requires-any-plugins: []  # at least one of these, when the list is not empty
conflicts-plugins: []     # never drawn when one of these is installed
minister: true            # false: never drawn as a minister perk
effects:
  - id: multiply_drops
    args: {multiplier: 1.25, fractional: true}   # without fractional, libreforge rounds 1.25 down to 1
    triggers: [block_item_drop]
    filters: {blocks: [wheat, carrots, potatoes]}
minister-description: ["&7+10% crop drops."]
minister-effects:         # optional weaker version for the minister
  - id: multiply_drops
    args: {multiplier: 1.1, fractional: true}
    triggers: [block_item_drop]
    filters: {blocks: [wheat, carrots, potatoes]}
minion-effects: []        # given to every EcoMinions minion, e.g. minion_speed
conditions: []
```

A perk whose plugins are missing is not loaded at all, so its effects from those plugins log no errors. One
startup line lists the perks left out; they load by themselves when the plugin is added.

A file with an error keeps its last good version on reload.

**Full blocks are never multiplied.** libreforge leaves every drop that is a full solid block out of
`multiply_drops` (its `effects.multiply_drops.prevent-duplication` option, on by default), whatever the trigger,
so that a placed block cannot be broken again for more. For the shipped perks this means Bounty and the Jester's
loot card give the normal wool from sheep, and Harvest Season gives the normal pumpkins. RoyalMayors cannot change
this from a perk file. A server owner who wants them multiplied can list the items under
`effects.multiply_drops.whitelist` in libreforge's own `config.yml` (for example `white_wool`, `pumpkin`). That list
applies to every libreforge plugin, so a whitelisted block that a player placed can be multiplied by any other
plugin's effect that has no `player_placed: false` filter.

A perk can also change every day: under `daily:` give named entries, each with a `description` and `effects`.
One entry is active each day (switching at midnight in `calendar.time-zone`, in a shuffled order with no entry
two days running), on top of the perk's own `effects:`. The bundled Wild Card is an example. Daily entries are
for the mayor (or the minister, when the perk has no `minister-effects:`); the perk's `conditions:` apply to every
entry. Adding, removing or renaming entries reshuffles the schedule from then on.

```yaml
daily:
  experience:
    description: ["&fToday: &7double experience orbs."]
    effects:
      - id: xp_multiplier
        args: {multiplier: 2}
```

### Fees, rates and other plugins

`royal_modifier` sets a named multiplier that other plugins read:

```yaml
- id: royal_modifier
  args: {key: auction_fee, multiplier: 0.5}
```

| Key | Read by | Effect |
| --- | --- | --- |
| `auction_fee` | RoyalAuctions | listing fee |
| `auction_tax` | RoyalAuctions | sales tax on a sold listing (when the tax is turned on) |
| `bazaar_spread` | RoyalBazaar | buy/sell spread, never below `trading.min-spread-multiplier` |
| `bank_interest` | RoyalBank, RoyalSkyblock bank | interest rate (server-wide) |
| `upgrade_cost` | RoyalSkyblock | island upgrade prices |
| `garden_visitor_timer` | RoyalGarden | visitor interval |
| `garden_pest_rate` | RoyalGarden | pest chance |
| `contest_frequency` | RoyalContests | contests per scheduled slot, rounded (server-wide, 1 to 10) |
| `contest_medals` | RoyalContests | medals of every bracket, rounded; needs `medals:` in brackets.yml (server-wide, 1 to 10) |
| `contest_brackets` | RoyalContests | `top-percent` of every bracket, up to 100 (server-wide, 1 to 10) |

After an upgrade, perk files added in a newer version (such as `contest_season` and `prize_pool`) are copied once
into `perks/`, but candidate files are not changed: add the perk ids to a candidate's `perks:` list to use them.

Each plugin clamps the value to its own safe range and behaves exactly as before when RoyalMayors is not
installed. Other plugins can read any key by reflection from
`com.mystipixel.royalmayors.api.RoyalModifiers` (`multiplier(UUID, String)`, `serverMultiplier(String)`).

There is deliberately no shop sell-price perk: a sell bonus would open a Bazaar to shop arbitrage loop.

### libreforge elements

- Effect `royal_modifier` (above).
- Conditions `mayor_is` (`candidate`, optional `minister: true`), `perk_active` (`perk`), `election_open`.
- Trigger `cast_ballot`: fires once per player per election. Use it to reward voting.

Rewards for voting: `ballot.rewards` in config.yml is a list of console commands run once per player and
election, when their first ballot is accepted (`%player%`, `%uuid%`). Changing the ballot or a redraw pays
nothing more. `announcements.boss-bar` (default `1h`, `0` off) shows a bar with the time left near the close; servers that
upgrade get it too unless they set `boss-bar: 0`.
The history menu shows every candidate's share for elections counted from this version on.

## Commands

| Command | Permission | |
| --- | --- | --- |
| `/mayor [history\|perks\|election]` | `royalmayors.use` | menus |
| `/election` | `royalmayors.use` | the ballot (casting needs `royalmayors.ballot`) |
| `/mayoradmin status\|start [length]\|end\|skip\|reroll\|pause\|resume` | `royalmayors.admin` | calendar |
| `/mayoradmin setmayor <candidate> [minister]` | `royalmayors.admin` | appoint now |
| `/mayoradmin void <player>`, `log`, `modifiers [player]`, `reload` | `royalmayors.admin` | |
| `/mayoradmin preview` | `royalmayors.admin` | who can stand in the next election, their perk pools, and why anything is left out |
| `/mayoradmin audit [hash]` | `royalmayors.admin.audit` | accounts sharing an address |

`royalmayors.bypass.eligibility` and `royalmayors.bypass.address` exist for staff test accounts; nobody has
them by default.

## Placeholders

`%royalmayors_<id>%`: `mayor`, `mayor_id`, `mayor_skin`, `minister`, `minister_id`, `minister_skin`, `phase`,
`time_left`, `election_number`, `ballots`, `voted`, `choice`, `perk_count`, `perk_<1-8>`,
`perk_<1-8>_description`, `candidate_<n>`, `candidate_<n>_id`, `candidate_<n>_percent`, `candidate_<n>_perks`,
`candidate_<n>_skin`, and for the last counted election `last_number`, `last_winner`, `last_winner_id`,
`last_minister`, `last_ballots`.

`*_skin` is the candidate's `skin:` value (a player name or texture), for NPC and hologram plugins that take one.

## Events

`ElectionOpenEvent`, `ElectionCloseEvent`, `MayorChangeEvent`, `BallotCastEvent` (cancellable), in
`com.mystipixel.royalmayors.api.event`.

## Networks

Set `storage.type: mysql` on every server, give each its own `server-id`, and copy `address-key.txt`. One
server holds a lease and opens and counts elections; the others pick up changes within a few seconds.
Candidate and perk files should match on every server.

## Building

JDK 25. `./gradlew build` writes the server jar to `bin/`. After an Auxilor update that moves libreforge,
bump `gradle.properties` to the version in `plugins/libreforge/versions/` and run
`tools/libreforge-abi-check.sh build/libs/RoyalMayors.jar <libreforge jar> <eco jar>`.
