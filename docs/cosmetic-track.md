# Optional cosmetic companion

This is not the full progression economy. Keep both flags off until isolated acceptance. Existing configurations and ordinary prize journal behavior are unchanged by default.

| Milestone | Qualifying wins | Independent sides | Arenas (DISTINCT / SHARED) | UTC days | Personal scoring | Grant |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| First Ascent | 1 | 1 | 1 / 1 | 1 | 2 min | koth_first_ascent |
| Contender | 5 | 3 | 2 / 1 | 3 | 30 min | koth_contender |
| Warzone Veteran | 25 | 10 | 3 / 1 | 14 | 3 h | koth_veteran |

**Which wins count?** The default `cosmetic-arena-scope: DISTINCT` preserves the
existing 1/2/3 unique-hill gates. With only WinterFell available that leaves
the last two tiers impossible. Explicit `SHARED` accepts eligible wins at
WinterFell and any future public hill in the same lifetime ledger. Do not
flip this automatically as arenas open or close. The day, opponent, share,
personal scoring and independent opposition rules do not change. Switching
alone issues nothing. A later qualifying result may complete an in-progress
tier based on recorded verified progress. Pending claims and delivered sets
remain earned under either setting. Switching back to DISTINCT while too few
hills are in rotation can prevent **new** completions; check the menu first.
Missing scope means DISTINCT; an invalid scope refuses companion activation.

Each row has one advancement, not a separate quest for each effect.
The three bundles unlock nine selectable cosmetics. First Ascent includes the Rimefall kill animation, the Summit Call join message and the Frostline Farewell leave message. Contender includes the Ember Sigil kill animation, the Emberwake death effect and the Standard Breaker kill message. Warzone Veteran includes the Black Banner kill animation, the Last Light death effect and the Beneath the Ice kill message. Kill animations stay at the site of a kill. Tag ownership never changes an equipped effect or enables a passive player trail.

All columns are required. Credit is individual, not a guild-wide grant. The application requires a qualifying winning contributor, the configured scoring share (at least 10%), 120 seconds or more of individual scoring and independent opposition per match, an accepted protection reservation, and a qualifying public source. Administrative and private-test starts cannot award these tags. Higher configured personal, opposition and roster thresholds still apply. Alias and mode variants of the same hill are not additional objectives. The challenge menu distinguishes loaded hills from the next eight days of scheduled starts. It uses the actual per-arena, global and blitz rotations, filters short rounds, and does not count aliases twice. Permission-dependent starts are unconfirmed; a schedule is not a guarantee of attendance or qualifying opponents. A Blitz series does not automatically qualify: each credited match must satisfy
the public-source, result, personal scoring, time and protection checks.
A first full series honor is not a cosmetic claim. The held exclusive quest
is unchanged and excluded.

## Player routes

- `/rewards` → **KOTH** and `/rewards koth` open the KOTH Rewards guide through
  the existing service. Each row is a tag followed by its three effects.
  Preview cards remain readable while the profile is off, but never grant or
  equip anything. **Back to Rewards** returns to the Tags dashboard if its
  command still belongs to Tags and the player has permission; otherwise close.
  `/koth` still opens the event dashboard, not the guide.
- `/koth eligibility` shows availability, minimums and how to redeem, or the
  paused message. Operational diagnostics remain under staff-only
  `/ekoth readiness`. `/koth challenges` shows individual progress and
  `/koth claims` delivers eligible earned tags. A disabled collection cannot
  deliver an outstanding claim, even when the award is already recorded.
- `/koth schedule` reads the same calendar as the scheduler. The next automatic
  slot includes its local date, time, zone and countdown. Player times are for
  that next date only; an elapsed slot or manual opener is not an upcoming
  automatic match. The clock and start rules are unchanged. No eligible
  automatic slots, a locked schedule and a disabled schedule have separate
  messages. Staff Crown IDs remain permission-gated.

## Isolated acceptance

Apply these values to the isolated environment's existing YAML files. Keep
the existing payout tables, arena data, and recorded firsts.

| Plugin file | Settings |
| --- | --- |
| EnthusiaTags `config.yml` | `koth-collection.enabled: true` |
| EnthusiaKOTH `progression.yml` | `enabled: false`, `cosmetic-track: true`, `cosmetic-arena-scope: SHARED` |
| EnthusiaKOTH `config.yml` | `reward-protection.enabled: true`, `reward-protection.require-opposition: true`, `leaderboards.server-firsts: true`, `crown-quest.enabled: false`, `crown-recovery.enabled: false` |

The tag-only progression setting enables all three cosmetic challenge bundles.
The separate full progression setting stays off to preserve normal match prizes.
The shared arena scope lets all three tiers progress even when WinterFell is the
only eligible arena. First Standard and First Victor use the server-firsts flag.
Blitz Pioneer uses an official guild series and a configured future cutoff.
Use the isolated example in [weekly rotation](weekly-rotation.md) with the
requirements in [Blitz Pioneer](blitz-pioneer.md) to exercise that honor.

Click a cosmetic in KOTH Rewards to preview it privately. The helmet cards
still open the challenge rules or claims. In `/cosmetics`, right-click to
preview, or hover a message to see how its template renders with sample names.

1. Check existing tags and challenge-award IDs for conflicts before opting in. Existing blank-tag awards are not rewritten, replayed or backfilled. Keep the original data and configurations.
2. Install the matching opt-in EnthusiaTags collection. Check all three definitions plus paired effects through /ekoth readiness. An older service, disabled collection or incomplete bundle must keep the original claim pending.
3. Confirm reward protection, a valid roster, working public scheduling, the actual region and active arena rotation. Keep full progression enabled=false in progression.yml. Only in the isolated profile set cosmetic-track=true and cosmetic-arena-scope=SHARED to exercise the one-hill path. The optional companion refuses competing pools, item packages, guild commands, alternate tag definitions and custom active challenges. Incompatible combinations retain the original mode and emit a diagnostic. Do not use for the manual launch event.
4. Observe exactly one ordinary guild prize and no progression money, items or XP. Test the winning contributor, an under-threshold teammate, a losing player and an unopposed win. A personal KOTH_TAG claim appears in the existing KOTH rewards menu. Use the existing Tags and Cosmetics menus to choose effects independently. Retries reuse the same player/challenge claim ID.
5. Test provider absence, retry, restart, replay, alias rotation and restricted access. DISTINCT keeps version 2 frozen decisions, SHARED uses version 3 with the explicit scope. Ordinary decisions remain byte-compatible version 1. Legacy TAG claims, even if they have the same tag ID, keep their original delivery contract. Only the new KOTH_TAG kind requires the complete bundle provider. Resolve outstanding held version 2/3 decisions and pending KOTH_TAG claims before downgrading the binary. To stop new awards, disable cosmetic-track between matches and leave the Tags provider installed for previously issued claims.

No new commands or permission grants. This is not release or deployment approval.
