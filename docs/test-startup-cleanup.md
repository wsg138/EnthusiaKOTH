# Optional Tags ordering

KOTH must not impose a Tags → Advancements → KOTH → Tags startup cycle. The original TEST patch assumed an older Advancements order. Keep #36's current **Advancements before KOTH** relationship. Only the optional Tags edge uses [load: OMIT](https://docs.papermc.io/paper/dev/getting-started/paper-plugins/). Do not rely on Tags enabling first. Optional class access stays on; Guilds, WorldGuard and PlaceholderAPI remain required.

The menu checks the enabled Tags plugin when opening a rewards page and before dispatching its optional links. The payout path checks the actual service at use time. Missing or incompatible services must retain a claim, not grant it or consume it. The seven-button home, staff-start checks and the current reward confirmation are retained.

## Verification

- StartupDependencyMetadataTest checks the Tags edge, class access, Guilds requirement and corrected Advancements order.
- Check the actual packaged descriptors with the matching Tags and Advancements builds. On an isolated server, verify no dependency cycle, all three plugins enabled and KOTH’s real provider available. From an ordinary client check the KOTH home, the claims page and the Tags/Rewards links. Repeat without Tags: the optional controls must disappear and the command must still work.
- No changes to command permissions, grants, stored data or deployment settings.
