# WinterFell opening evidence: read-only

This draft only adds evidence for the **manual 3 PM Eastern, December 12, 2026**
WinterFell opener. It does not award XP, change start permissions or run a
match. The ordinary winner, gold, advancements, server-first and scheduling
paths are unchanged. No First Standard prerequisite.

## Contract

A committed winner and an ordinary planned payout header are required for a
public ADMIN start at `koth2`, guild Conquest, allies off, 900s regulation,
no automated occurrence, and at most 120s of normal warmup. The eligible start must
be within [20:00,20:15) UTC to allow a short manual launch delay. No eligible
winner means no receipt. A previously won match, a scheduled round, a private
test and a staff announcement are not substitutes. Never edit a receipt by hand.

`EnthusiaKothPlugin.winterFellOpeningProofV1()` is a read-only map of strings
for the paired operator tool. It joins the committed match winner to the
ordinary match journal and checks the event ID, guild ID, venue and times.
The marker is recorded only after normal winner/fairness and payout planning,
in the previously empty note of the PLANNED match header, never on an item.
With protection OFF, no protection row should exist. If it was active for this
match, the matching arena audit must be present and accepted. Rejections and
mismatched audit states always hold; no new protection row is manufactured.
Fields are `event`, `guild`, `started`, `reserved` and `won`; times are UTC ms.
The fixed query returns no proof for a second candidate, malformed origin,
a mismatched event or winner, missing history or an older build. Errors
must be treated as a hold. The resolver brackets the normal synchronous
Guilds callback with the stored reservation and win times. A delayed award
outside this interval needs separate attribution, not a guessed credit.

## Restricted verification if the earlier binary is still running

First establish the manual public opener's actual start and event UUID from
legitimate operator records. Use a host-local, read-only connection if a
review is authorized; do not copy either database or list player records.
Bind that exact event ID (do not infer it from a nickname, announcement or
the first guild listed in a leaderboard).

```sql
SELECT h.event_id, h.entity_key, h.arena, h.won_at, p.at_ms AS reserved_at,
       a.accepted, p.state AS ordinary_prize_plan
FROM koth_win_history h
JOIN koth_legacy_payouts p ON p.event=h.event_id AND p.arena=h.arena
  AND p.target=h.entity_key AND p.slot=-1 AND p.kind='MATCH' AND p.state='PLANNED'
LEFT JOIN koth_reward_audit a ON a.event_id=h.event_id
WHERE h.event_id=? AND h.arena='koth2' AND (a.event_id IS NULL OR (a.accepted=1 AND a.arena=h.arena))
  AND h.entity_key LIKE 'guild:%' AND p.at_ms BETWEEN 1797105600000 AND 1797107700000;
```

This diagnostic is **not** proof of a manual source on builds predating this
marker. No broad DB search, record export, manual XP or grant follows it.
A missing or ambiguous fact means leave the supplement pending. This PR
cannot add evidence retroactively. Acceptance requires testing the exact
reviewed binaries, provider retention, stale permissions, queue/race cases
and a release plan; it is not permission to deploy or restart.
