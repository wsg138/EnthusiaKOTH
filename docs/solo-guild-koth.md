# Solo and Guild KOTH rewards

Local build for review. The new track defaults to off. No live changes.

## How to earn and claim

Open `/koth challenges` for progress and `/koth claims` for prizes. Each qualifying contributor earns their own milestone tag and item bundle once. Guild progress follows the individual player. Solo and Guild results count separately.

Only accepted public matches count. Existing minimum contribution, scoring time, contest and integrity rules apply. The first three Solo milestones keep their original requirements. Contender requires at least three opponents, three UTC days and 30 minutes of scoring. Warzone Veteran requires ten opponents, fourteen UTC days and three hours of scoring. Shared scope allows a single eligible arena. Previous unlocks remain earned, with no automatic second payout or retroactive bundle. Historical verified wins count toward the next award when another eligible match completes.

| Wins | Solo | Guild |
| --- | --- | --- |
| 1 | First Ascent Â· totem, 8 golden apples, 32 XP bottles | United Â· totem, 4 golden apples, 16 XP bottles |
| 5 | Contender Â· 2 netherite ingots, enchanted golden apple, 2 shulker boxes | Vanguard Â· netherite ingot, enchanted golden apple, shulker box |
| 25 | Warzone Veteran Â· 4 ingots, 3 enchanted apples, Swift Sneak III | Warbound Â· 2 ingots, 2 enchanted apples, Swift Sneak III |
| 50 | Hillbreaker Â· beacon, Silence trim, 5 enchanted apples | Conqueror Â· beacon, 4 ingots, 3 enchanted apples |
| 100 | Sovereign Â· 5 ingots, 8 enchanted apples, Wind Burst III | Dominion Â· 4 ingots, Silence trim, 5 enchanted apples |
| 200 | King of the Hill Â· 8 ingots, 3 beacons, 16 enchanted apples, 2 Wind Burst III books | Dynasty Â· 6 ingots, 2 beacons, 10 enchanted apples, Wind Burst III |

Ingots are netherite and all enchantments are stored on books. No netherite blocks, dragon eggs or elytra. Cash and guild XP settings are unchanged.

Each eligible victory also produces one saved random prize. The Solo winner receives it. For Guild wins one qualifying contributor is selected at random. Chances are 25% for 16 golden apples, 20% for 64 XP bottles, 15% for two totems, 12% for one ingot, 10% for two shulker boxes, 8% for an enchanted golden apple, 5% for a netherite upgrade template, 3% for a beacon and 2% for Swift Sneak III.

The original three bundles remain intact. Hillbreaker unlocks Volcanic, King of the Hill unlocks Golden Victory and Warbound unlocks Crimson Slash. Claim United for a guild win announcement, Vanguard for a guild join message and Dynasty for a purple and gold celebration. Guild effects apply on future qualifying events after the tag is granted. No new cape, banner, crown, guild name gradient or guild emoji.

## Activation and verification

1. Back up the SQLite data and both plugin configurations. Test both jars together on a local server using the existing dependencies. Leave full progression disabled. In KOTH progression.yml use `enabled: false`, `cosmetic-track: true`, `split-vanilla-rewards: true` and `cosmetic-arena-scope: SHARED` for a single hill. Keep independent opposition and scoring minimums at least 120 seconds.
2. In Tags config.yml set `koth-collection.enabled` and `koth-collection.split-vanilla-rewards` to true. Keep `koth-collection.pack-fonts` false for readable fallback text until both client paths are verified. Merge the companion Tags resource-pack/assets/koth directory into the Java pack. Retain the network pack, including its original three KOTH fonts and all artwork. Bedrock needs separate validation and font support before enabling custom fonts network-wide.
3. Check both modes, a rejected match, held match review, a repeat click, an inventory with no room and a reconnect. Verify tag previews, tab, nametags, chat, particles, guild announcements and permission visibility. Inspect any REVIEW claims against saved inventory before manually reconciling. Duplicate delivery is possible if an uncertain grant is manually reissued without checking.
4. To stop new split awards disable the KOTH split switch. Keep the matching Tags catalog available while outstanding claims remain. Retain the updated KOTH jar for saved item claims.


## WinterFell objectives

Set `team-objectives.enabled` to true in KOTH config.yml. The jar leaves this switch off until configured. Enable it between events, before the next schedule is queued. Recheck any already announced slots before switching. Preserve existing protection, arena, economy, inventory and progression settings. The rewards switches are independent.

| Rule | Solo Capture | Guild Conquest |
| --- | --- | --- |
| Win | Reach the capture target after any decay | Lead on points at the end |
| WinterFell regular target | 120 seconds | Highest score after 15 minutes |
| Contested | Pause the hold while the holder stays | Pause scoring and keep points |
| Holder leaves | Lose progress each second off the hill | Keep points |
| Time expires | No winner without a full hold | Existing overtime and objective tiebreaks apply |
| Player feedback | Blue bar with holder and hold progress | Yellow countdown with leading guilds and points |

If a rival steps in at 119 of 120 seconds, the holder stays at 119 until alone again. One more uncontested second wins. When a player leaves, their own progress decays every second until they return or reach zero. The next holder uses their own progress. For example, a player leaving at 90 seconds and returning after 10 seconds has 80 seconds left on their score and needs 40 more seconds to win. The arena setting `decay-per-second` controls the rate. The default is 1.0 and invalid or nonpositive values fall back to 1.0. The match clock continues during a contest.

The default boss bar turns red during a contest. Custom titles remain supported. The action bar shows individual hold progress or the player's guild points. Wins remain subject to contribution and opposition checks. An uncontested win can end the round without unlocking rewards.

For the saved two-slot WinterFell weekly schedule without a seed, regular matches use Solo at 1 PM and Guild at 3 PM in America/New_York. Existing seeded draws and fixed Blitz slots keep their configured modes. The saved Blitz Pioneer setting is Guild. Private tests, Moving and Score keep their existing rules.

Guild points per uncontested second use each hill's rate table. If absent, the saved global table gives 0.20, 0.35, 0.55, 0.75, 0.85 and 0.90 with one through six players. Unlisted counts use the existing 1.0 fallback. Presence scoring cannot override these two objectives while enabled.

## Verification plan

Check the regular schedule across preview and admission, override presence in both queued modes, retain the reward family, pause a 119-second hold for ten ticks, resume it, check decay after a takeover and verify that fractional decay stops at zero, stop scoring during guild contests and keep decimal ties exact. On a test server, verify a full Solo hold, a failed hold at timeout, faction changes, guild overtime, the default HUD and a protected payout in each mode. Confirm the next Blitz series before rollout. Disable the switch between matches to return to the arena's configured family.

## Review evidence

The implementation separates mode selection, objective progress and reward eligibility. It retains the three original challenge IDs and stores each milestone and its claims in the same SQLite transaction. The original advancement projection still covers those three. Staff must check uncertain inventory delivery before reissuing items.

The new tests first failed on missing catalogs, missing objectives and progress loss on departure. After correcting those paths, the offline Gradle test and shadowJar build on base 2fd0fd5 passed with 807 tests passing and two skipped. The SQLite test simulates 201 wins per mode, replays, all 12 milestone pairs, 402 rolls and a rejected private event. Objective tests cover contested holds, per-player decay and takeover, scoring ties and schedule selection.

Review caught a staff claim history ordering regression, a menu callback initialization error and a guide navigation loop. These were corrected before the final run. The jar and tests are local. In-game inventory delivery, HUD and cross-client visuals still need validation.
