package com.re2thor.hud;

/**
 * Weapon names and their ammo item ids, from the game's own item names (re2_hud.c item_name):
 * 0x01 knife, 0x02-0x04 and 0x13 handguns (0x04 the custom one), 0x05/0x06 magnum, 0x07/0x08
 * shotgun, 0x09-0x0B the grenade launcher with each kind of round in it, 0x0C bowgun, 0x0D Colt
 * S.A.A., 0x0E spark shot, 0x0F sub-machine gun, 0x10 flamethrower, 0x11 rocket launcher, 0x12
 * gatling gun; ammo 0x14 handgun bullets, 0x15 shells, 0x16 magnum bullets, 0x17 fuel, 0x18-0x1A
 * grenade / flame / acid rounds, 0x1B machine gun bullets, 0x1C spark shot, 0x1D bolts.
 */
final class Weapons {
    private Weapons() { }

    static boolean isWeapon(int id) {
        return id >= 0x01 && id <= 0x13;
    }

    static String name(int id) {
        switch (id) {
            case 0x01: return "Knife";
            case 0x02: case 0x03: case 0x13: return "Handgun";
            case 0x04: return "Custom handgun";
            case 0x05: return "Magnum";
            case 0x06: return "Custom magnum";
            case 0x07: return "Shotgun";
            case 0x08: return "Custom shotgun";
            case 0x09: case 0x0A: case 0x0B: return "Grenade launcher";
            case 0x0C: return "Bowgun";
            case 0x0D: return "Colt S.A.A.";
            case 0x0E: return "Spark shot";
            case 0x0F: return "Sub-machine gun";
            case 0x10: return "Flamethrower";
            case 0x11: return "Rocket launcher";
            case 0x12: return "Gatling gun";
            default: return "Weapon";
        }
    }

    /** Ammo item id for a weapon, or -1 when unknown / not applicable. */
    static int ammoFor(int id) {
        switch (id) {
            case 0x02: case 0x03: case 0x04: case 0x0D: case 0x13: return 0x14;
            case 0x05: case 0x06: return 0x16;
            case 0x07: case 0x08: return 0x15;
            case 0x09: return 0x18;
            case 0x0A: return 0x19;
            case 0x0B: return 0x1A;
            case 0x0C: return 0x1D;
            case 0x0E: return 0x1C;
            case 0x0F: return 0x1B;
            case 0x10: return 0x17;
            default: return -1;
        }
    }

    /** The knife has no count. */
    static boolean showsCount(int id) {
        return id != 0x01;
    }

    /** Ammo items: their count always shows. */
    static boolean isAmmo(int id) {
        return id >= 0x14 && id <= 0x1D;
    }

    /** Healing items: first aid spray, the herbs and their mixes. */
    static boolean isHealing(int id) {
        return id == 0x23 || (id >= 0x26 && id <= 0x2E);
    }
}
