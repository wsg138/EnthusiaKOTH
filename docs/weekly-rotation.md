# Exclusive weekly KOTH calendar (off by default)

## WinterFell regular modes

Set `schedule.weekly.normal-mode-seed` to a stable integer such as `94173021` for a single regular Conquest arena with guilds enabled. Omit the key to retain the default Guild mode. The setting applies to regular weekly slots only. Blitz, manual starts and special events keep their own rules.

Each regular slot gets a reproducible 50/50 draw. Two consecutive Solo or Guild slots force the next regular slot to use the other mode. Blitz weekends and missing spring clock hours do not consume draws. The cap counts scheduled slots, including missed or cancelled slots. It does not count games completed by players. Keep the calendar and seed unchanged to preserve announcements and pending matches across restarts. Changing either can change projected modes.

The player schedule displays the chosen mode next to each regular time. Verify both modes on an isolated server before rollout.

This opt-in calendar owns **automatic** starts only. It is not a deployment, a roster decision, or authorization to place or start an arena. Existing installations with no weekly section, or with weekly.enabled false, retain the additive daily and Blitz behavior and IDs.

## Calendar

Set general.timezone to the explicit IANA zone. In schedule.weekly, set:

- enabled: true, after configuration review.
- normal-from and blitz-from: quoted ISO **local** date-times, YYYY-MM-DDTHH:mm. Each must land exactly on an entry in times. The second must be later and on one of schedule.blitz.days. Ambiguous or nonexistent cutoffs are rejected.
- times: unique quoted HH:mm wall times. These replace per-arena schedules, schedule.times and schedule.blitz.start-times; those legacy fields are not edited or added to this calendar.
- normal-arenas: an explicit ordered list of enabled arena IDs. For Blitz, set a separate explicit schedule.blitz.arenas list. Empty, disabled, unknown or held entries prevent loading; there is no fallback to all enabled arenas.
- allow-moving: false by default. Moving is excluded by arena **family** and by the legacy moving ID. Also leave all Moving arena entries disabled for a release without that mode, and check roster and lock state before launch.

Set schedule.blitz.enabled to true, set an explicit list of schedule.blitz.days, and review rounds, round-seconds, capture-seconds and break-seconds. No series may overlap the next local start or run past local midnight. In a DST gap a missing daily slot is skipped; a repeated hour fires at its first offset only. The runtime also checks elapsed slot length on short DST days. The regular roster rotates by local date and chronological slot; Blitz uses the existing date/slot shift followed by successive rounds. Team rules are unchanged: ignore-factions forces solo, otherwise Conquest is guild and other families use the existing deterministic mode selection.

Leave the **master schedule.enabled off** while validating. The first match may be separately operator-started under the existing locks. A normal calendar slot is eligible at or after normal-from. Before blitz-from, the weekly days still run normal KOTH. At and after blitz-from, the selected local weekdays have Blitz only. All other days have normal KOTH only. An empty selected group does not silently restore regular KOTH.

## Fixed-clock acceptance case, not a production profile

America/New_York; 05:00, 13:00, 21:00; normal-from 2026-12-13T13:00; blitz-from 2026-12-18T13:00; Friday, Saturday and Sunday selected. No automatic Saturday launch or Sunday 05:00. Fifteen normal starts through Friday 05:00 inclusive. Eight Blitz **series**, not eight individual rounds, through Sunday 21:00. Normal resumes Monday at 05:00. A subsequent complete Monday–Sunday week has 12 normal starts and 9 series. The Friday 05:00 thereafter belongs to Blitz. Local times stay fixed over DST; 21:00 to 05:00 can span seven or nine elapsed hours.

## Changing locations during a series

The in-game pre-start warning uses the remaining whole seconds (rounded up), including after a late tick. A ten-second lead no longer reads as one minute. Discord retains its separate configured minute warnings.

Each entry in schedule.blitz.arenas points to its own arena ID and capture center, possibly in another loaded and reachable world. Different IDs in this roster must resolve to different world / block locations. The first venue shifts by date and slot, then each round advances through the ordered list. Shorter lists cycle; one ID deliberately remains fixed. Use at least as many unique venues as rounds if no repeats are wanted. The existing next-round chat message includes the upcoming world and block coordinates alongside its name and countdown. No teleport is performed. Check access, travel time during breaks, protection, and the measured build footprint separately.

## Handoff and rollback

Before changing calendar, roster or clock settings, confirm an idle server, no outstanding queue, activation, pending start or world-wait records, no prior event/warning for the same slot, and a safe interval outside catch-up and warning windows. Avoid switching calendars in the middle of a slot. Existing event and claim files remain authoritative: do not clear, rename or rewrite them. Claims are distinct across calendars, so a change cannot retrospectively undo a start or notice already delivered. New weekly IDs are namespaced. A valid regular pre-cutover handoff for the same instant, arena and team mode retains its old durable ID. Recovery fences other legacy or stale rows when opting in and weekly rows after opting out. A fenced queue entry is retired via the existing durable invalid-entry path, not run as another match. Incompatible pending claims are retained for review. The existing normal catch-up limit remains ten minutes. A delayed Blitz start gets at most the remainder of its original play window, never the break or the following round.

Acceptance requires the reviewed merged artifact, comparison with running and staged versions, a fresh saved-config diff, explicit arena/Blitz choices and isolated rehearsal with that exact merge. An overlapping or running event is a hold; do not hot-reload through it. Verify next start, per-date schedule, first-only warnings and the Blitz preview after authorization. To roll back during an idle window, turn the master scheduler off and reconcile claims and queue before restoring the older config. Do not merely disable weekly while leaving legacy or Blitz clocks armed.


## Explicit Blitz rules by weekday

The inactive [review overlay](configuration/blitz-rotation-example.yml) preserves
WinterFell, the Friday–Sunday 13:00 Eastern slots, 300-second rounds and ten-second
breaks. It does not enroll new arenas, move the capture point, or edit the world.
An opted-in profile must list exactly the configured Blitz weekdays, and exactly
one static objective rule per round:

- **Guild Control:** only the uncontested controlling guild scores; highest score at the buzzer.
- **Solo Hold:** uncontested hold accumulates and decays while away; the highest
  remaining hold wins at the buzzer. The regular Solo early-win threshold does
  not suppress a measured Blitz win.
- **Guild Presence:** every guild on the hill scores at once, including when contested.
- **Solo Presence:** every player on the hill scores at once, including when contested.

The round's native mode determines its reward type. Solo does not pay Guild XP or
guild-bank Raw Gold. There is no new player command or payout amount. Pioneer
requires one mode and one objective across an entire protected series; the
overlay reserves Sunday for that race and does not reset any historical award.
The local date cutover leaves past slots and their occurrence IDs unchanged.
Before applying or rolling back the overlay, wait for no active/queued Blitz and
back up the existing plugin configuration, database, and operational state files.
New explicit-rule queue rows contain one trailing field and are read by this
build; old builds should only be restored once those rows are drained. No direct
queue/database edits are necessary. A queued row never silently adopts a new
preset after config changes; a mismatch is fenced.
