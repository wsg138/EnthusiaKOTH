# KOTH presence scoring

## Scope and rollout

The December 12 opener exposed a gap between fighting on the hill and earning exclusive control. For all formats, set `presence-scoring.enabled` to true in the server config. Fresh installs include this setting. Existing configs without it retain their previous rules. The earlier `guild-presence.enabled` option alone still selects only public non-Blitz guild rounds. Turn both off to revert. The service freezes scoring rules at activation.

| Round | Scoring and timing |
| --- | --- |
| Solo and ignore-factions | Each eligible player scores independently, including guildmates. |
| Guild | Each guild represented earns one point per sample regardless of headcount. |
| Capture, Score and Conquest | Use the static objective and full match duration. |
| Moving | Use the moving objective and its current footprint. |
| Blitz | Use the round's player or guild identity. No extra time. Apply the configured in-slot decision or draw on a tie. |
| Private practice | Only admitted participants score or see match feedback. Conquest practice is available with all-format scoring. No public rewards or Discord result. |

## Implementation and review

1. Sample the objective on the existing 20-tick clock. Count each scoring identity separately, including allied guilds. Preserve each member's own participation. No capture multiplier, decay, early capture or backfill during stalls.
2. Show the top three in the bossbar and on the optional KOTH sidebar. Leave existing sidebar owners alone. Use the actionbar for personal feedback. Display order breaks ties by ID for stability only.
3. Freeze the regulation scores at the timer. Outside Blitz, a positive tie opens a 90-second window for a 10-second uninterrupted hold among the tied leaders. Eliminated players or guilds cannot block that hold. Existing match resolution, if enabled, handles unresolved overtime. Empty rounds give no prize.
4. Block new potion invisibility on the objective and remove existing potion invisibility on the scoring tick. Exclude spectators, creative players and players marked vanished. Check staff metadata and potion behavior with the actual staff plugin before rollout.
5. Retain opposition measurements against the candidate when protection withholds a win. Only a verified winner can receive credit. Joined alliance groups still cannot qualify as independent opponents. Evidence uses the final protected alliance grouping. A guild that became allied during play can therefore still be excluded from eligible opposition. Raw shared samples remain in the protection audit.

## Verification

On December 12, the all-format build based on 71d5bee passed 773 tests with two optional contract tests skipped. The separate LumaGuilds 3.0.0 contract run passed all 25 checks. Gradle shadowJar and git diff --check passed. The timed placeholder regression initially returned 1m 30s and now returns N/A. The solo overtime test verifies frozen scores before cleanup and exactly one recorded win afterward.

Local shaded jar SHA-256 is `EDB764AB6EABF48E27EBAA8D2F5DBAB62FFEFAE8862EC578E2D2FFC654624A62`. Includes the previous standard payout option. No deployment. Live client behavior and the LoreItems contract remain unverified.

The original guild-only mode failed all five solo checks covering four arena families and forced solo. The first private test run rejected Conquest. Tests also cover guildmates on opposite solo sides, Blitz slot limits, overtime with an eliminated third player, private audience isolation and configuration migration.

On the working tree based on 71d5bee with the earlier standard payout option, the initial shared-hill regression expected two one-point scores and observed an empty map. A second regression observed zero opposition seconds after a veto despite 30 scored seconds. The tests cover shared credit, no stack bonus, participation, target bypass, top three, finalist eligibility, staff exclusion, evidence retention and payout isolation.

Before production, test a server with three guilds, a staff observer and an occupied sidebar. Check the bossbar width, splash and lingering potions, moving point, tie deadline, one settlement and unchanged Blitz scheduling. No historical rewards are replayed.

### December 12 HUD and PvP follow-up

Keep three ranked names readable alongside a timer and a personal or guild score. Use KOTH gold and cream, distinct medal colors, and literal names capped at ten code points in the bar. Scoring and payout rules remain separate from formatting.

The new PresenceHudTest initially failed to compile because the formatter was missing. After wiring both display paths, JDK 21 offline Gradle shadowJar and test passed with 776 passing and two skipped. The tested local jar SHA-256 was `C259E12235D2BF36C22EC2796E6AE832C2244ADDCEBF93FCBAC4DBBA77FCDB79`.

On isolated Leaf 26.3, three bots exchanged attack packets across public Conquest and Score rounds. The server recorded four kills across four rounds. Dawn recorded the last two with the sidebar intact. Glacier and FainNeito each won 24–16–15 in their respective formats. Each recorded win had one acknowledged payout. Glacier's bank rose from 1,000 to 2,000. Alpine's earlier first capture also earned Taking the High Ground (2,500 guild XP). The solo test used a local Vault provider with 125 credits per win. Strict opposition withheld an unopposed payout and the standard-win override paid it in a new round.

The lab used a four-second opposition threshold and zero account age and playtime minima. Production economy, player eligibility and load remain unverified. No deployment.

### Release checks on December 12

The 30-client loopback test used 30 guilds, 480 attack attempts, 30 seconds required opposition and synthetic accounts exempt from age and playtime. All clients lost health. During the round, five-second samples showed 20 TPS and mean tick times of 1.7 to 3.0 ms. The longest sampled combat tick was 87.5 ms. An earlier burst of guild creation overlapped a 1,182.9 ms maximum in the one-minute window. This lab does not establish production capacity.

The repeat cap correctly blocked Alpine's third win against prior rivals, but the original presence path discarded the precise refusal. The regression expected UNRANKED:REPEATED_OPPONENT and received null. After using the detailed reservation result, the same local guild won 38–33–33 and received the opponent-limit notice with no credit. A separate run with seven days and 120 minutes required excluded the fresh bots. Unit tests cover the exact eligible boundary.

The final local build passed 777 tests with two skipped. The 31 Discord tests cover mock transport, role scope and message lifecycle. Production configuration and live delivery are separate checks.

### Live countdown regression · December 12

Keep the final second visible until the existing match deadline. Use the same rounded-up duration for the HUD, timed progress, event messages, holograms and placeholders. Preserve the actual cutoff, reward decisions and scoring cadence.

Before the fix, the placeholder returned 0s with 1 ms left and Moving returned an empty progress bar with 100 ms left. Whole-second subtraction and truncation discarded fractional time. The shared countdown uses the full duration and returns zero at or after expiry. The boundary tests cover fractional and whole seconds, including a hologram just one nanosecond before expiry.

Offline JDK 21 test and shadowJar passed with 778 tests passing and two skipped. The isolated build SHA-256 was A473F551983DE92995540065E6717E9EB751EF432B4D23C30CFD6B741C56695C. Review confirmed that deadline comparisons and payout code were unchanged.

Three loopback clients each recorded all 108 regular countdown values across 24-second Conquest and Moving matches and two 30-second scheduled Blitz matches. Every sequence reached 1s without skipping, repeating or displaying 0s. Conquest went to overtime at 24–24, then Alpine held alone for ten seconds. Solo Blitz ended 30–14. Guild Blitz drew without overtime. Local only, no deployment.

### Guild names in the boss bar

Resolve each ranked guild by ID and prefer its registered name to its styled chat tag. Use plain, high-contrast labels without custom glyphs in the HUD. In the three-leader view, short names leave room for longer ones; only names that exceed the shared budget are shortened, and an ellipsis signals the cut. Keep scores, rank order, chat styling, and reward behavior unchanged.
