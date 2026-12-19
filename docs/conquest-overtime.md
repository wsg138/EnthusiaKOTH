# Conquest overtime

## Scope

`conquest-overtime.enabled` is **false by default**, including on an older saved configuration.
Set it to `true` in the intended test profile before activation. This is a server-level
opt-in for otherwise public Conquest matches, not an arena placement, schedule or reward switch.
Fixed-length Blitz, private tests, Capture, Score and Moving keep their existing rules.
No new public command or permission is needed. Staff with `enthusiakoth.admin` can privately
audition the four vanilla notes with `/ekoth sound overtime`.

## Match rules and acceptance criteria

* At regulation expiry a single positive leader wins normally. A tie for first freezes those
  leaders. If nobody scored, any eligible side may claim the point. Neither a missing grant nor
  a rejected win opens another chance at a payout.
* The event ID, arena, contributor ledger, protection roster, score map and start payment stay
  together. The same event continues to block conflicting starts. No new start or payout is
  emitted at the phase boundary. Neither regulation points nor speed bonuses shorten the hold.
* The first eligible side alone on the point for ten consecutive observed seconds wins.
  The first observation starts at zero. Progress tolerates one tick of scheduler jitter, but
  victory requires ten full elapsed seconds. If the tenth sample is just early, the server
  checks the hill again on the next tick before awarding anything. Empty ground, rivals
  (including nonleaders), a change
  of control or a gap over 1.5 seconds breaks the hold. Existing direct-ally assistance applies
  only where enabled. Helpers do not gain a contributor grant merely by keeping control.
* The hard deadline is the original regulation end plus 90 seconds. A complete hold observed
  at the deadline may win. No post-deadline samples, missed-window replay, random selection or
  automatic win on timeout. If fewer than ten seconds remain before the first observation,
  do not announce an unwinnable race. A timeout or failed protection check pays nothing.
* The original completion path still decides eligibility, reserves the outcome and records a
  win and either verified progression or the ordinary journaled payout. Integrations should
  use the completion winner, not infer it from the frozen standings. A valid overtime win can
  have an empty regulation score map.

## Presentation

The normal notification preference applies. One opening chat line goes to subscribers.
The title and cue go to the configured capture regions plus players standing on the hill.
The horn, thunder and descending bells start at ticks 0, 4, 12 and 26. Delayed notes check
that the same event is active and the original listener is still online, following KOTH
and within the audience. `display.start-title`, `display.start-effects`, `display.actionbar`
and `sounds.enabled` retain their roles. No world effect or custom resource pack is required.
The bar shows contest/reset or the current hold. Existing language files are not overwritten;
missing `koth.overtime.*` keys read from the bundled English defaults.

## Isolated verification

1. Use a local-only world and two independent test sides with no real economy or webhook.
   Start a public Conquest with a short regulation period, no allies and a circular zone.
   Keep both on the hill through zero. Check the title once, an open-race chat message,
   the four sounds and the contested action bar. Move one side out, then back in at nine
   seconds. Confirm a reset and no payment.
2. Leave one side alone through ten seconds. Check the normal completion event once, the
   same match ID and one local reward record; verify the display clears. Repeat after an
   equal positive score, letting a nonleader contest without winning. Verify neither a
   muted observer nor a player outside the audience hears the local cue.
3. Leave the hill empty through the deadline; verify no reward, one completion and a freed
   arena. Stop a separate match during the cue and verify delayed notes do not escape.
4. Confirm outright positive wins, protection rejection, old config and Blitz behavior.
   Server-side dispatch and mock tests alone do not establish actual client audio or rendering.
