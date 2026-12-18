# How the tracker works

A room you have been in is red while an item is still in it and green once it is empty. The
tracker reads each room's item spots from its scripts (`Pl0/Rdu`, `Pl1/Rdu`), with the
conditions they are placed under (Leon's or Claire's second scenario, the difficulty), and the
game's own flags for the items picked up, so an item meant for another scenario doesn't keep
a room red.

The tracker keeps nothing of its own: the game keeps the rooms you have seen and the maps you
have found in the save, so a load shows that save's map. The first time the game runs it
unpacks its floor maps into `tracker/` in its folder for the tracker to draw.

The trackers of this project and RE3's share one design and one interface to the game
(`NativeState`: snapshot, heartbeat, use, combine, sort, item names), so that they can later
become one module, for example in a single APK with several games.
