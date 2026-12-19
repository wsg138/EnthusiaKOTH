# Countdown for a manually started KOTH

Use `%enthusiakoth_next_koth_time%` or a KOTH schedule hologram for normal scheduled matches. Neither represents a manually planned opener while the scheduler is off. This optional Skript example displays a published start time without scheduling or starting an event. It is not bundled in the plugin or loaded by this repository.

Set the Unix timestamp in **seconds**, the text label and a safe, visible position. Pick a unique entity tag for each countdown and leave enough room for players to see the fixed display from the approach. Yaw 0 is the fixed, south-facing orientation used by this example. The default deadline of 0 leaves the example inert. To use it, save a scoped copy in the server's existing Skript configuration and reload only that script. Do not enable, change, or reload the KOTH schedule for this countdown.

```vb
options:
    deadline: 0
    label: Set opening date and timezone
    display-tag: koth_manual_opener_example
    world-name: world
    x: 0.5
    y: 80.25
    z: 0.5

function kothExampleOpeningTick():
    set {_deadline} to {@deadline}
    if {_deadline} <= 0:
        stop
    set {_world} to world "{@world-name}"
    if {_world} is not set:
        stop
    set {_spot} to location at {@x}, {@y}, {@z} in {_world}
    if chunk at {_spot} is not loaded:
        stop
    set {_seconds} to ceil({_deadline} - unix timestamp of now)
    loop text displays in radius 1 around {_spot}:
        if scoreboard tags of loop-entity contains "{@display-tag}":
            set {_display} to loop-entity
            exit loop
    if {_seconds} <= 0:
        if {_display} is set:
            execute console command "minecraft:execute in minecraft:overworld positioned {@x} {@y} {@z} run minecraft:kill @e[type=minecraft:text_display,tag={@display-tag},distance=..1]"
        stop
    if {_display} is not set:
        spawn a text display at {_spot}
        set {_display} to last spawned entity
        add "{@display-tag}" to scoreboard tags of {_display}
        set billboard of {_display} to fixed
    set {_h} to floor({_seconds} / 3600)
    set {_m} to mod(floor({_seconds} / 60), 60)
    set {_s} to mod({_seconds}, 60)
    set text of {_display} to colored "&6&lKING OF THE HILL%nl%&fOpening match in &b%{_h}%h %{_m}%m %{_s}%s%nl%&7{@label}"

on skript load:
    kothExampleOpeningTick()

every 1 second:
    kothExampleOpeningTick()
```

This example assumes the named Bukkit world is the vanilla Overworld dimension `minecraft:overworld`; keep the lookup and cleanup dimension aligned if adapting it to another world. Before release, read back the fixed orientation and two decreasing values from the single tagged display. In an isolated test with a short future deadline, verify the display disappears instead of going negative and that no match starts. Test unload/reload of the relevant chunk before relying on automatic cleanup. Stop this temporary script once the opener has passed; use the normal schedule hologram for recurring matches.
