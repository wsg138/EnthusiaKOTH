# Crown legacy reward hold

- During the initial release, the legacy `sovereign_crown` challenge is neither
  exposed nor awarded, even in previously frozen policies. The display name
  for the future quest is Crown of Sorrow. The ID and previously stored records
  are unchanged.
- Existing Crown tag and relic claim rows are unchanged. They do not appear in
  player claims, enter startup retry, or dispatch through Tags or LoreItems.
  Already granted tags, accepted deliveries, and existing items are not revoked.
- The hold matches the immutable challenge prefix and the tag or relic suffix
  and kind, even for historical noncanonical owner components. Other
  challenges and claims retain their existing behavior.
- This change does not award, exchange, transfer or recover the Crown of Sorrow.
  Those operations require a separate verified custody implementation. It does
  not imply physical uniqueness. That implementation, which keeps this hold in
  place, is tracked separately in `crown-quest-event-design.md`.

Tests exercise the pending-claim boundary and new challenge-award behavior.
The repository has no project-local EARS or SPEAR state helpers; this file records
the scoped requirements and evidence. TEST and live provider behavior are not
established by local tests.
