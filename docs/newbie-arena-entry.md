# Newcomer protection and KOTH admission

A player whose osNewbie protection is active can enter the arena grounds but cannot enter the capture point. For stationary points this uses the configured scoring shape, height, and custom block footprint, including between matches. A public moving match uses its current point, not a fixed barrier at its origin. The gate does not use the wider WorldGuard, arena protection, or schematic rebuild region and never consumes protection.

Normal movement, teleports and portals are checked on entry. A protected player who logs in inside a capture point or would respawn in one is sent to a world spawn outside all capture points; the same correction applies to protected vehicle passengers crossing a boundary. Existing players can leave normally. The denial goes to private chat at most once every three seconds, so osNewbie can keep its countdown in the action bar.

osNewbie is optional on other installations. When it is installed but cannot answer, KOTH denies capture point entry rather than assuming protection has ended. There are no command, permission, arena, or saved data changes.

Before rollout, verify the in-game WinterFell footprint and that the peppermint remains reachable from outside it. Check a protected player's walk, pearl and player-issued teleport into the capture point and into the allowed arena outskirts, then repeat after protection ends.
