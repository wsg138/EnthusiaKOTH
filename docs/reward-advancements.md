# KOTH reward advancements · release and acceptance notes

## When this must be loaded

**For personal First Standard credit, the contributor journal must be loaded
before the first eligible public guild win.** The preceding build (f388c30)
can award the lifetime guild honor and its ordinary prize without this patch.
For a progression-off manual opener, it does not persist the qualifying
individual scorers. A restart *after* the win cannot recover them.

The lifecycle snapshot contains teams and team scores, not personal qualifying
seconds. The protection audit has team activity and exclusions. LumaGuilds
broadcasts its shared capture and streak receipts to online guild members;
those are not proof of taking the hill. Presence, a roster, a later recruit, a
guild-bank deposit, and a name in chat are not substitutes for scoring evidence.
Do not reconstruct a First Standard or guild Pioneer roster from these sources.
An older first remains on the leaderboard without fabricated personal credit.
A solo title has its own immutable winning player UUID.

## The white-banner Enthusia tab

KOTH extends the **existing Guild Mastery spine** on the white-banner Enthusia
tab. This is not a new tab, a replacement for Guilds, or the orange-logo
rewards tree. The paired EnthusiaAdvancements pilot provides the additive
`registerKothBranch` capability. Older renderers show no new KOTH cards
rather than opening a separate tab. When the Guilds host is absent, projection
waits instead of creating a substitute. Neither condition stops gameplay,
evidence capture, existing claims, or server-wide honors.

The pilot keeps the original `lumaguilds_mastery:root` icon, stone background,
title, and every existing key, parent and coordinate. The 3.0.43 catalogue
ends at row 32.5. A single connected KOTH section extends the same spine at
rows 34 and 35.5 with the same one-column spacing. First Standard, First
Victor and Blitz Pioneer sit in an independent firsts row. The next row
is only three helmet milestones, each naming its tag and three effects.
Hidden rows collapse. There are no nine additional cosmetic requirements.

The wire IDs use the isolated `lumaguilds_mastery:koth/` prefix. KOTH keeps
its own logical `ekoth` keys, SQL evidence, owner and catalogue entries; this
never rewrites a Guilds record or migrates legacy UAA rows. No card grants,
queues, retries or pays anything. A solo player can view and earn solo cards
without a guild, without granting Guild Mastery or even its tab root. The
cosmetic catalogue matches EnthusiaTags.KothCollection; no ambient trail.

| Milestone | Kill animation | Join or death | Leave or kill message |
| --- | --- | --- | --- |
| First Ascent | Rimefall | Summit Call (join) | Frostline Farewell (leave) |
| Contender | Ember Sigil | Emberwake (death) | Standard Breaker (kill) |
| Warzone Veteran | Black Banner | Last Light (death) | Beneath the Ice (kill) |

Three distinct helmets mark the tiers. With both rows present there are
61 original nodes plus 6 new cards. Firsts use one criterion; only milestones
need a progress meter. See [the source and scope matrix](cosmetic-track.md)
for eligibility, limits and operators' opt-in checklist.

The three milestone cards remain visible while the cosmetic track is off and
show that unlocks are paused. The existing opt-in switch controls earning.
Do not enable progression on a manual opener to make cards appear. Unrelated custom
challenges keep their keys and progress. A colliding historical bundle gets an
`archive/` display prefix; the claim ID never changes.

* **Milestones:** existing percentages, capped at 99 until the player's approved
  protected win has both its award and its exact typed `KOTH_TAG` claim.
  An earned claim can still be pending. Only delivery to the Tags provider
  unlocks the three choices. An old `TAG` or a selected cosmetic cannot
  complete the milestone. Use `/koth challenges` to check the active rules
  and `/koth claims` to redeem. Check the grant in `/tags` and `/cosmetics`.
* **First Standard:** the lifetime guild result plus personal scoring at the
  configured contributor threshold, committed on that winning event. Protection
  must verify a real opposing side, a stable roster and eligibility. Invalid
  accounts, allies, non-scoring members and late joiners do not qualify.
* **First Victor:** only the official lifetime solo winner's UUID.
* **Blitz Pioneer:** only the first completed official series, not a round. For
  guilds take the union of qualifying contributors to the champion's winning
  rounds in that series, even if another guild took the final round. For solo
  use the single champion. An unfinished or invalid series earns nothing.
* **Crown of Sorrow:** deliberately excluded by the existing source gate.
  No queue receipt, staging acknowledgment, completion percentage, tag or
  legacy relic claim can award the card or play audio. A future separate
  release must prove durable issuance, not merely eligibility. The companion
  pilot has the one-shot Last Watch presentation contract for that future
  work. This patch does not wire it to a quest or change custody.

## Recovery and verification

The only schema addition is `koth_honor_contributors(event_id, guild_key,
player_id)`. A new win captures witnesses in a savepoint inside the existing
transaction. Failure to store optional proof must not retry an economy payout.
Replay cannot add witnesses. Rollback to the earlier plugin leaves this table
unused; do not drop it. The personal honor cache follows the three immutable
title slots. Receipt reads are bounded and invalidated by commitment and
claim transitions. Reconciliation is silent, not a celebration. Shared UAA
teams are skipped. No new commands, permissions, whitelist edits or config
migrations are required.

Run `test shadowJar`, then the separately gated provider checks with their
actual provider artifacts. On a local, empty-world fixture verify owner-only
branch registration, independent guild and solo cards, an incomplete Blitz, a
full series, pending/sending versus persisted delivery, two ordinary players,
rejoin, restart and a zero-award case. With the cosmetic track enabled only
on the fixture, compare all 60 earlier cards plus the original root with
the archived pilot, then scroll down through both new rows. Keep screenshots
of the original section and the new section on the same tab. With the
track off and no history, verify that all three milestone cards appear with
paused unlocks, alongside any armed or existing honors.
Verify the Crown is absent and no sound is fired. Review the exact merged
candidate against live and already staged artifacts before any rollout.

The paused-track regression test failed on the merged baseline with an empty
branch. The patched KOTH suite and shaded build passed. Focused checks then
verified shared-scope YAML loading, Crown exclusion, and all nine reward-menu
preview routes. The companion renderer passed 75 tests, including placement
beneath the original spine. Client appearance and production activation have
yet to be verified.
