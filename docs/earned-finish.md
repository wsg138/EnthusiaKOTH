# Earned finishes (isolated candidate)

## Requirements and risks

* On activation, `match-resolution.enabled: true` opts public Capture, Conquest, Score and Moving
  matches into one resolution policy. Neither `keep-inventory` nor team mode changes the policy.
  Private tests, staff stops and technical interruptions do not create a victory.
* Keep early captures and unique positive leaders. Ties use one 90-second window anchored to
  regulation: 10 consecutive seconds alone wins. With a positive tie only the tied leaders can win,
  but any rival can reset the hold. With no points any eligible side can hold. Blitz judges at
  regulation instead of extending a fixed slot. Moving uses its moving point throughout.
* At the final bell, compare the leaders by uncontested scoring samples, then confirmed time on
  the objective, then first earned uncontested point, first confirmed presence and actual entry
  order. The same ordering resolves a scoreless fight, including after a Capture RESET.
  Each side gets at most one observation per scoring tick regardless of size or multipliers.
  Movement and teleport callbacks are provisional: the next legal on-point sample must confirm
  the participant. Online list, map insertion, player identity, team name and randomness never
  decide an otherwise tied result. No invented score or contribution is added.
* A single unscored appearance is not sustained play. Without any eligible action, or with no
  objectively distinguishable finalist, cancel instead of declaring a fictitious result.
  Cancellation after consuming the full match does not refund the paid start. Administrative
  cancellation, shutdown or activation failure retains its existing refund path.
* Only an accepted result can touch ranked wins, firsts or payouts. A failed participation or
  opposition gate or a confirmed repeat limit is identified as an unranked objective result
  in chat and Discord only. The public `COMPLETED` winner remains null for unranked results:
  downstream Guilds observers can award XP based solely on that field. The SQLite transaction
  distinguishes a confirmed repeat from a duplicate event ID without a second read or a schema
  change. An unknown/duplicate reservation or a failed audit never promotes a runner-up.

## Acceptance

Exercise order reversals, missed ticks, action ties, absent participants, simultaneous samples,
objective resets, allies, opt-out/old config, protected results, exact deadline, fixed Blitz,
completion observers and one journaled reward. Validate the server paths on a separate loopback
fixture; audit activated flags independently from source. No new command, storage schema, event
schedule or production activation.
