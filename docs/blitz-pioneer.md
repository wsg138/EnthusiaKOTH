# Blitz Pioneer: first full official series

A single **Blitz Pioneer** record belongs to the player or guild that wins the first
complete, ranked, official Blitz series. Count the rounds each side wins. In a tie,
the side with the latest round win **among the tied leaders** wins the series. The
last-round winner does not automatically win. This is one server record, not one per
mode, weekend or season. It grants no extra money, Guild XP, item or member permission.
Ordinary per-round payouts, First Standard and First Victor remain separate.

## Contract

* Off by default. Use a fresh, explicitly reviewed weekly Blitz launch cutoff, before the
  first official start, and one authoritative persistent stats database. Never infer
  all-time firsts from ordinary historical wins: those rows do not contain a series ID.
* One series has one team mode and at least two rounds. Every round must resolve to a
  unique, committed weekly occurrence in sequence and the same frozen plan. Each round
  can have a different arena; a series follows the scheduled slot, not the venue. A
  one-entry roster intentionally repeats the same venue with new ordinal/event IDs.
  Each round must keep the same scoring rules and capture footprint. A changed
  floor mask disqualifies the combined series even if the arena ID did not change.
* Every round requires a protected, ranked objective winner. Private tests, manual starts,
  no play, missing opposition, confirmed repeats and staff cancellations cannot earn it.
  A skipped round disqualifies that series. Keep the existing anti-farming limits.
  An ordinary round win paid under the unopposed-win exception remains a normal
  win, but that round is void for Pioneer and cannot complete a qualifying series.
* Only the transaction creating the record can announce it. Reopening a view or restarting
  cannot replay chat. An interrupted unresolved result holds the honor for review; do not
  clear the database or change the cutoff to re-open it.

## Configuration and release boundary

There is no additional command, grant path or public whitelist entry. The first
complete official series is scoped to the weekly calendar's **blitz-from** launch.
Use the existing `/koth blitz` and the appropriate Players or Guilds Lifetime tab of
`/koth leaderboard`. Titles follow the winner's UUID, with a sanitized name snapshot
when that player or guild subsequently becomes unavailable.

* `schedule.weekly.blitz-pioneer-mode: "OFF"` preserves legacy selection. Only
  `"SOLO"` or `"GUILD"` opts a weekly calendar into one competitive mode throughout
  its Blitz rounds. Regular calendar slots are unaffected. Solo is incompatible with
  Conquest; a Guild series cannot include an ignore-factions arena. The release plan
  is **GUILD**, `schedule.blitz.arenas: [koth2]` (WinterFell), no additional venue.
  No arena, clock, teleport, command or protection setting is turned on by this patch.
* Use the [weekly calendar](weekly-rotation.md), objective resolution and reward
  protection with verified opposition. Check actual anti-repeat limits and minimums
  before release; e.g., a third win over one opponent at the default two-win cap
  remains unranked. Never weaken farming protections just to issue this honor.
* After verifying authoritative history, load the opt-in config before the first
  intended Blitz. The master schedule can remain disabled during this step. A fresh
  or changed launch timestamp cannot be armed at/after that instant. A prior launch
  record cannot be overwritten or reset by editing the calendar. Preserve the full
  database and operational files across updates. One database, not independent shards.
* Reopen on the same data without re-announcing. The existing first-win opt-in flag
  is independent: enabling Pioneer neither claims an ordinary first nor requires an
  all-time Guild or Solo first to be available. Only the existing win path pays.

## Failure handling

Every qualifying activation records a LIVE reservation before the round plays, keyed
by event ID, occurrence, slot, and (series start, ordinal). A clean no-play, blocked
win or staff stop voids its own row. A crash, ambiguous stats write or unresolved
accepted result remains LIVE; do not promote a later series. Ordinary gameplay,
currency and XP do not depend on the optional title transaction.

The final round's RANKED transition and singleton claim share a SQLite transaction.
Each ranked row requires a matching accepted audit, opponent evidence and existing
ordinary win. Reports are reconstructed in ordinal order. An interruption after the
commit can suppress chat; it cannot re-issue the record. On a registration, stats or
settlement error, hold classification until staff review original event IDs, history,
audit and schedule state. Do not clear a LIVE row or replay a payout as a workaround.

```sql
SELECT launch, armed, champion_series, champion_event FROM koth_blitz_pioneer;
SELECT series, ordinal, rounds, mode, arena, status, event_id, won_at
FROM koth_blitz_rounds ORDER BY series DESC, ordinal LIMIT 48;
```

## Acceptance

Check a Solo series, a Guild series with rotating venues, a tied series whose last winner
is not a leader, and an outright leader who does not win the last round. Exercise disabled,
late enable, mixed modes, stale IDs, skipped ordinals, cancellation and unranked results;
replay the terminal delivery, race two writers, interrupt a commit and reopen the same DB.
Check the existing player views and ordinary progression and rewards separately.
