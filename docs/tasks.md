# KOTH delivery checklist

Reconciled 2026-10-09 against fetched canonical main `2ad0b693caaaf2ce5011579152fd4b54b7b55f5b` and GitHub merged PR records. Checked items establish source delivery only. Server/client acceptance is separate. Earlier verification documents retain historical branch/test observations.

## Completed source work

- [x] BANK-001: system guild-bank dispatch and conservative transactions; [PR #1](https://github.com/FainNeito/EnthusiaKOTH/pull/1) merged. Real balances remain a TEST gate.
- [x] KOTH-101..106: notification toggle, global start/winner, regional spawn/warzone/market captures, 10% contributors, durable cooldown/team gates and inventory/XP preservation; [PR #2](https://github.com/FainNeito/EnthusiaKOTH/pull/2) merged.
- [x] SETUP-001..006: disabled drafts, editor/wand/WorldGuard selection, private preview and atomic save; [PR #3](https://github.com/FainNeito/EnthusiaKOTH/pull/3) merged.
- [x] EXP-001..008: schedule/reward/display editors, information/teleport, window standings, SCORE, lifecycle API and bounded concurrent events; [PR #4](https://github.com/FainNeito/EnthusiaKOTH/pull/4) merged.
- [x] ABUSE-001..007: alliance accounting, frozen membership, opposition/account gates, bounded recipients, durable repeated opponents and audit; [PR #5](https://github.com/FainNeito/EnthusiaKOTH/pull/5) merged.
- [x] Combat follows MaceGuard's current warzone rotation; actual region coverage remains a TEST gate.
- [x] PROG-001..008: verified challenges, fixed event pool, immutable packages, durable claims, lifetime relics, audit/readiness/reconciliation and companion projection; [PR #6](https://github.com/FainNeito/EnthusiaKOTH/pull/6) merged.
- [x] Actual Guilds artifact contract suite exists: 16 provider cases and 296 ordinary passing cases (one provider-only skip) recorded in delivery evidence.
- [x] Source manual reviews and hosted build gates completed for merged features. CodeRabbit skipped automatic review; this is not independent approval.
- [x] Alliance API [LumaGuilds #220](https://github.com/BadgersMC/LumaGuilds/pull/220) and projection [Advancements #21](https://github.com/BadgersMC/EnthusiaAdvancements/pull/21) merged.
- [x] Advancements [#22](https://github.com/BadgersMC/EnthusiaAdvancements/pull/22) retires AxKoth. Old capture tokens cannot authorize verified progress/rewards.
- [x] Prepare inactive challenge/reward candidate and provider mapping: [challenge-reward-plan.md](challenge-reward-plan.md), [progression-test.yml](configuration/progression-test.yml). Values remain drafts until TEST; no installed tags/templates claimed.

## Remaining integration and configuration

- [x] PAPI-001..004: formatted current/next/arena names, controller capture percentage and capture time remaining, with private visibility and explicit no-target mode semantics. See [display-placeholders.md](display-placeholders.md).
- [ ] Accept these placeholders in TEST displays/holograms after installation, including native RGB/emoji rendering and private/playerless visibility.

- [x] HOOK-001..005: configurable Discord embeds, cancellation/no-winner messages and event-owned editable live status implemented; local tests/manual review passed. Hosted checks/source delivery are recorded on the PR; see [discord-webhooks.md](discord-webhooks.md). Real Discord acceptance remains separate.
- [x] User confirmed TEST webhook delivery, start role ping and live updates editing the same message on 2026-10-10. The winner flow exposed duplicate result output.
- [x] HOOK-006..007: optional start-only Discord role mention with explicit allowlist; local tests and manual review passed. See [discord-start-role.md](discord-start-role.md). TEST notification acceptance confirmed by user.
- [x] HOOK-008..009: finalize one live message and post a result only as fallback; see [discord-single-result.md](discord-single-result.md) for regression evidence.
- [ ] Accept corrected winner/cancellation/no-winner output on TEST after installing the correction; current server acceptance applies to the previous build.

- [x] NAME-001..004: optional arena display names in Area setup, atomic persistence and player presentation, with stable IDs for schedules/stats/challenges and duplicate-label-safe display ownership. See [arena-names.md](arena-names.md) for source/local evidence and deferred TEST acceptance.
- [x] NAME-005..008: color/hex/emoji arena labels, scoped Minecraft rendering, plain Discord labels and visible-character validation. See [arena-name-formatting.md](arena-name-formatting.md) for local/source evidence and deferred native glyph acceptance.

- [x] Implement flow cleanup: enchanted wooden selection axe, compact /ekoth hub/help, Area → Rules → Review with save/discard guards, consistent progression navigation and owner-registered /rewards KOTH menu API. See flow-cleanup.md for local/source proof and remaining TEST gates.
- [ ] Merge matching EnthusiaTags navigation PR and verify both installed versions before TEST acceptance of /rewards → KOTH.

- [ ] Merge owning [network PR #171](https://github.com/BadgersMC/enthusia-network/pull/171) after current-head checks; account lacks merge access. Integrity pin head `2708f8f` passed public Build `37892096786` and local `buildAll` including Display. Recheck the latest pin/head before merge; trusted private Display-inclusive release build remains a separate gate.
- [ ] Reconcile old server config by key. Preserve real arenas/assets and active Advancements pilot; disable TEST Discord guild-role writes and legacy payouts before loading candidates.
- [ ] Accept arena identities/geometry and attainable challenge requirements; draft relics require four distinct arenas.
- [ ] Calibrate opposition, age/playtime, repeated opponents, scoring floor and optional roster/start gates on TEST. Protection/progression remain disabled until then.
- [ ] Select event currency/item budgets and balanced package definitions; verify actual guild XP command/amount.
- [ ] Register/check tags, prepare the genuine helmet LoreItems template, and accept Java/Bedrock helmet visuals.
- [ ] Recheck canonical source, network pins, clean artifact versions/hashes and runtime APIs before activation.

## Deferred TEST and player acceptance

- [ ] Run [test-acceptance.md](test-acceptance.md): independent/allied teams, brief/uncontested opposition, roster/relation edits, alternate aliases and repeated wins.
- [ ] Verify contribution boundaries, fixed aggregate payouts, package ownership, simultaneous relic reservations and no private/admin/advancement bypass.
- [ ] Verify real bank/currency/XP balances, queue versus delivery, offline/full inventory, restart/disk failures and ambiguous payout reconciliation.
- [ ] Verify death/drops/XP, notifications/rejoin, region/rotation coverage, concurrency, schedules and Java/Bedrock menus/items.
- [ ] Record isolated TEST storage, backups and rollback; never import TEST ownership or claims into production.
- [ ] Obtain production activation authorization separately; source merge/build is not live acceptance.

## Scope decisions

Alliance anti-abuse, selectable packages and guild recognition are approved and implemented; production values remain pending. Cooperative allied capture as a gameplay mode, database replacement and arbitrary leaderboard/web resets are not implemented or approved by this checklist. Kill tracker counts remain cosmetic. Historical AxKoth comparisons remain reference material, not runtime dependencies.

Evidence: priorities-verification.md, arena-setup-verification.md, expansion-verification.md, anti-abuse-verification.md, companion-api-verification.md, progression-verification.md, exclusive-rewards.md.

## Match integrity source work (INT-001..007)

- [x] Implement contest evidence, bounded win-trading reports, audited durable reward/challenge holds, UTC event currency/item caps and stable physical arena identities.
- [x] Implement opt-in start readiness and private own-result/claim/challenge breakdown. New enforcement disabled/zero until TEST.
- [x] Local/full/provider verification and manual source review; [PR #8](https://github.com/FainNeito/EnthusiaKOTH/pull/8) merged at `2ad0b69` after final-head `4e3cddd` Build `37891803581` passed. See match-integrity-verification.md for historical evidence and provider-readiness-verification.md for this follow-up.
- [x] Implement nonblocking bounded KOTH definition-query readiness, proactive refresh, unsupported-provider fallback and real LoreItems API contract suite.
- [ ] Merge companion LoreItems definition query into its authoritative main and verify the later installed runtime before enabling item readiness. Unsupported providers block starts without creating a probe item.
- [ ] TEST calibration: contest boundaries, holds/restart/review permissions, budgets across allied aliases/UTC rollover, renamed/copied/displaced hills, delayed preflight failure/refunds and Java/Bedrock result menus. No server testing performed here.
- [x] Update network PR #171 to merged integrity source and verify public/local combined build at `2708f8f`. Follow-up readiness pin/head checks and maintainer merge remain separate gates.

## FORMAT-001: reachable progression rewards

Use the 21-entry Rewards frame for challenges, claims, package choices and results. Keep the classic seven-button KOTH home, staff history and the permanent-choice confirmation. The body and callbacks share the same clamped page. Navigation must never select a package or substitute a different owner's claim.

Verification: ProgressionLayoutTest checks the reserved slots. ProgressionPackagePagingTest enters through the claims command, turns pages, cancels and returns to the second page, then selects package 23 only at confirmation. ArenaStartAccessTest retains the classic home and staff-only routes. ProgressionMenuInteractionTest rechecks ownership, top inventory and permissions on the next tick. No new command, data migration or award.

## KOTH opening rules and guild HUD · 2026-12-13

From 88a1790, keep scoring and visibility rules unchanged. Use the configured prefix and bundled fallback for the opening announcement. Render colors and gradients before clipping standings to ten visible code points. Keep solo names literal and scope guild styles to labels.

Two focused failures before implementation covered raw tag clipping and the missing rules template. Reviewed the HUD, sidebar, capture and overtime paths. Tested Guild, Solo, Blitz, Unicode clipping, RGB endpoints, action isolation and overtime labels. Offline JDK 21 Gradle test shadowJar passed (791 tests, 0 failures, 0 errors, 2 skipped). Confirmed bundled language file and PresenceHud in the shaded jar. No client visual check, staging or deployment.
Review follow-up: plain ampersand and mixed section-code / MiniMessage regression failed before the label correction. Both focused test classes passed afterward (7 tests). The above 791-test run predates this follow-up. See PR CI for the final suite.

## Return to the KOTH reward preview - 2026-12-17

From 2903179, pair the KOTH menu with EnthusiaTags' guarded preview return. A challenge tag previews in chat, and each tag, cosmetic or private guild sample returns to its original detail page. In the classic grid, right-click a tag to preview; left-click still opens rules or claims. Re-check the player, permission and current challenge before rebuilding. An older Tags provider can still show its original sample; it does not provide the new return behavior. No new command or award.

Private Leaf 26.3, two non-op Java protocol players via /rewards: 12 split tags and 15 effects, then 3 classic tags and 9 effects. Each returned once to the same view with no viewer sample sent to the nearby observer. Verified the single private chat line matched the rendered tag frame, the previous left-click rules action, shift-right rejection and cancellation after navigating away. Automated packet tests, not a native visual check or release.

Review follow-up: the private Java test ran with Tags installed. Without the optional Tags class, the initial helper linked TagService while constructing its Kotlin lambdas and failed before lookup. Resolve the service first. Standalone guild samples still play, while tag and cosmetic buttons report unavailability. Cover the absent class separately from a provider that lacks the new callback, and never replay a sample that already started.
