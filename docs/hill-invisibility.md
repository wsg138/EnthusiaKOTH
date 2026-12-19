# Temporary hill invisibility suppression

[Player request](https://discord.com/channels/1410303324745371709/1581914340645408902) against 7d1cb43 (PR 59). Keep the existing presence scoring restriction. Return only the unexpired portion of a pre-existing effect after the player leaves the last eligible live hill.

## Design and review

Save the original effect and server tick only after successful removal. Reuse the static and moving hill predicate for potion blocking and release. Check for exits on the existing one-second service tick and at event cleanup. Milk and death discard the entry. Quit restores it before logout. A newer effect wins. Newly blocked potions are not banked. No database or config changes. In-memory state cannot survive a hard crash.

## Verification

The initial timer tests failed to compile because HillInvisibility was absent. Three timer tests subsequently passed. Directly mocking the Bukkit effect type failed without a registry. Five service cases use a mocked potion boundary for stationary and moving hills, cancellation, milk discard and replacement. Java 21 offline Gradle test and shadowJar succeeded with 798 passed, 2 skipped, 0 failed. No live server testing, staging or restart.

On a test server, time a potion across a hill crossing and verify its amplifier, particles and icon. Repeat after milk, death, disconnect, overlapping hills, match end and plugin reload. Verify staff vanish is unaffected and new splash effects remain blocked.
