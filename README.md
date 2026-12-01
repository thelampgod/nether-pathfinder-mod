# Nether Pathfinder Mod
Fabric mod for Minecraft 1.21.4 that provides a command line interface and renderer for [Nether Pathfinder](https://github.com/babbaj/nether-pathfinder).

Requires [Fabric API](https://modrinth.com/mod/fabric-api).

Terrain that isn't loaded is predicted from the seed using **1.12.2 nether generation**. Chunks you have loaded are used as they actually are.

## Rerouting
Like Baritone's elytra mode, the path is kept valid against the real world, but you do the flying:
- Every loaded nether chunk is fed to the pathfinder, replacing the terrain predicted from the seed.
- The part of the path ahead of you that runs through loaded chunks is checked for obstructions a few times per second, using the same line of sight test the pathfinder uses.
- When it's blocked, a detour from your position back onto the path at the edge of the loaded area is calculated and spliced in. If rejoining would mean going backwards, or the detour can't be found, the whole path is recalculated from your position.
- If the new path still runs into the same obstruction, it is ignored instead of recalculating forever.

`;cancel` stops calculating and rerouting but keeps the path on screen, `;reset` removes it.

https://www.youtube.com/watch?v=ZvwEgLHpX9o

## Usage
Commands are prefixed with `;` and typing just `;` in game will print the complete help text.

Currently this it looks like this:
```
Commands:
help: Print this message

pathfind: Run the pathfinder (prepend '~' for relative coords)
;pathfind <x> <y> <z> <x> <y> <z>
;pathfind <x> <y> <z>
--seed <seed>
--noraytrace  do not simplify the result of the pathfinder

thisway: Pathfind n blocks in the current direction
;thisway <distance>
--seed <seed>
--noraytrace  do not simplify the result of the pathfinder

addseed: Set the seed for the current server
;addseed <seed>
--ip <String>

cancel: Stop calculating and rerouting the path

reset: Stop rendering the path
```
By default it will use the seed for 2b2t.
