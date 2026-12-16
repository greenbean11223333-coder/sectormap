# Sector Map mod (NeoForge 1.21.1, server side only)

Players need no mod. Everything runs on the server.

## What it does
- Hosts the sector map website on its own port (default 8123) and keeps all data in `sectormap/store.json`.
- Map and game are live together: claims, captures, wars, news show up on the page within a second, and map events appear in game chat as `[Map] ...`.
- `/sector`            where you are: sector, owner, capture state, your team
- `/sector capture`    start a 20 minute capture of the enemy sector you are standing in
- `/sector claim`      claim an unclaimed sector you stand in
- `/sector abort`      call off your own team's capture (defenders must kill the attacker or push them out)
- `/sector join <team>` / `/sector leave`   link yourself to a map team (a vanilla scoreboard team with the same name also works)
- `/sector border`     toggle a particle wall around your current sector
- `/sector link`       (op) prints the admin link
- Capture overlay: a boss bar with a countdown for everyone in the sector, and a flame wall on the sector border.
- A capture aborts if the capturer leaves the sector, dies, logs out (60 s grace after a server restart), leaves the overworld.

## Install on the server
1. Build the jar (see below) and put `sectormap-1.0.0.jar` in the server `mods/` folder.
2. Unzip `sector-map-web.zip` into the server folder so you get `sectormap/web/hr`, `sectormap/web/lv`. (`index.html` is written by the mod itself.)
3. Open port 8123 (TCP) in your host's panel. Start the server.
4. The console prints the player link and the admin link. Keep the admin link private. The token is in `sectormap/config.json` (change port/bind there too).

## Build the jar with a free GitHub account
1. Create a new repository, upload everything in this folder (the `.github` folder too).
2. Open the Actions tab, run "build" (it also runs on every upload), download the `sectormap-jar` artifact.
Or locally with JDK 21: `gradle build`, jar is in `build/libs/`.

## Changing the page
`tools/make_web.py <artifact-source.html> web/index.html` rebuilds the game version of the page, then copy it to `src/main/resources/sectormap/index.html`.

## Tests (no Minecraft needed)
`javac -d out src/main/java/net/sectormap/*.java tools/*.java && java -cp out CoreTest`

## Notes
- Capital timers (24 h release/removal, random pick) run on the server, so they work even when nobody has the map open.
- Only the attacking team or the admin can abort a capture, on the map or with /sector abort.
- Data is saved every 10 seconds and on shutdown. News keeps the newest 300 items.
