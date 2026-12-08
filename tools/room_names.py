"""Room names for the bottom screen, made on the PC and kept out of the repository.

RE2 names only its save rooms (for the save list), so the tracker's room names come from a fan
map site's named areas: evilresource.com's RE2 map pages carry, for every floor picture, an
image map of the rooms with their names. Those are read in a browser into areas.json (see
AREAS below) and matched here, room by room, to the game's own floor maps (the tracker's
maps.json, as re2_hud.c writes it on the Thor). Nothing from the site goes into the repository;
the result, names.json, is pushed to the Thor's tracker folder, where GameMap reads it.

  python tools/room_names.py build/names            # areas.json + tracker/maps.json in there
  adb push build/names/names.json /sdcard/Android/data/com.re2thor.game/files/tracker/

AREAS: on https://www.evilresource.com/resident-evil-2/maps/<page> for each of the five pages
(raccoon-city-streets, police-station, raccoon-sewers, raccoon-city-outskirts,
underground-laboratory) every <map name="re2_<floor>_map"> becomes
  "<floor>": {"s": [image width, height], "a": [[title, "rect" or "p", coords, link], ...]}.

Each game floor is paired with the site's picture of it (FLOOR below), the rooms are fitted onto
it (a scale and offset found by search), and each room takes the area most of it falls in.
fix.json in the same folder, {"10F": "name", ...}, overrides rooms the fit gets wrong; the
script prints every room with its overlap so those stand out.
"""
import itertools
import json
import os
import re
import struct
import sys

# The game's floor (maps.json "file") and the site's picture of it.
FLOOR = {0: 'cityarea1', 1: 'cityarea2', 2: 'policestation2f', 3: 'policestation3f', 10: 'policestation1f',
         11: 'policestationb1', 20: 'sewagedisposal', 30: 'sewerb1', 31: 'sewerb2', 40: 'vacantfactoryb1',
         41: 'vacantfactory1f', 50: 'laboratoryb1', 51: 'laboratoryb2', 52: 'laboratoryb3', 53: 'laboratoryb4',
         54: 'laboratoryb5', 60: 'transport'}


def poly(a):
    c = [int(v) for v in a[2].split(',')]
    if a[1] == 'rect':
        x0, y0, x1, y1 = c
        return [(x0, y0), (x1, y0), (x1, y1), (x0, y1)]
    return list(zip(c[0::2], c[1::2]))


def inside(p, x, y):
    n, c = len(p), False
    for i in range(n):
        x0, y0 = p[i]
        x1, y1 = p[(i + 1) % n]
        if (y0 > y) != (y1 > y) and x < (x1 - x0) * (y - y0) / (y1 - y0) + x0:
            c = not c
    return c


def label(site):
    """The site picture as a grid of area numbers (-1 outside every area)."""
    w, h = site['s']
    lab = [[-1] * (w + 1) for _ in range(h + 1)]
    for k, a in enumerate(site['a']):
        p = poly(a)
        xs = [q[0] for q in p]
        ys = [q[1] for q in p]
        for y in range(max(min(ys), 0), min(max(ys), h) + 1):
            for x in range(max(min(xs), 0), min(max(xs), w) + 1):
                if inside(p, x + .5, y + .5):
                    lab[y][x] = k
    return lab


def tim_pictures(path):
    """The TIM pictures in a file (4 or 8 bits a pixel): (width, height, colour of each pixel)."""
    d = open(path, 'rb').read()
    out, i = [], 0
    while i + 8 <= len(d):
        if d[i:i + 4] != b'\x10\0\0\0' or struct.unpack_from('<I', d, i + 4)[0] not in (8, 9):
            i += 4
            continue
        flag = struct.unpack_from('<I', d, i + 4)[0]
        o = i + 8
        blen, _, _, cw, ch = struct.unpack_from('<IHHHH', d, o)
        clut = struct.unpack_from(f'<{cw * ch}H', d, o + 12)
        o += blen
        blen, _, _, pw, ph = struct.unpack_from('<IHHHH', d, o)
        pix = d[o + 12:o + blen]
        if flag == 8:
            w, idx = pw * 4, [b for x in pix for b in (x & 15, x >> 4)]
        else:
            w, idx = pw * 2, list(pix)
        out.append((w, ph, [clut[v % len(clut)] for v in idx]))
        i = o + blen
    return out


def shapes(m, d):
    """Each room's points on the map: the floor picture's pixels it is drawn from (picture 2),
    or its whole rectangle when the picture can't be read."""
    pics = []
    p = os.path.join(d, 'tracker', f"map{m['file']:02d}.tim")
    if os.path.isfile(p):
        pics = tim_pictures(p)
    out = []
    for r in m['rooms']:
        u, v, rw, rh, x, y = r[:6]
        pts = []
        if len(pics) > 2:
            w, h, col = pics[2]
            pts = [(x + dx, y + dy) for dy in range(rh) for dx in range(rw)
                   if v + dy < h and u + dx < w and col[(v + dy) * w + u + dx]]
        out.append(pts or [(x + dx, y + dy) for dy in range(rh) for dx in range(rw)])
    return out


def score(pts, lab, cells, size, fit, step):
    """How well the rooms land on areas, times how much of the areas they cover."""
    s, t, ox, oy = fit
    w, h = size
    hit = tot = 0
    cover = set()
    for room in pts:
        for xx, yy in room[::step]:
            X, Y = int(xx * s + ox), int(yy * t + oy)
            tot += 1
            if 0 <= X <= w and 0 <= Y <= h and lab[Y][X] >= 0:
                hit += 1
                cover.add((X // 6, Y // 6))
    return hit / max(tot, 1) * len(cover & cells) / max(len(cells), 1)


def best_fit(pts, site, lab):
    w, h = site['s']
    cells = {(x // 6, y // 6) for y in range(0, h, 6) for x in range(0, w, 6) if lab[y][x] >= 0}
    allp = [q for room in pts for q in room]
    x0, y0 = min(q[0] for q in allp), min(q[1] for q in allp)
    x1, y1 = max(q[0] for q in allp) + 1, max(q[1] for q in allp) + 1
    best = (-1, None)
    for s in [1.4 + 0.1 * i for i in range(12)]:
        for t in (s * 0.9, s, s * 1.1):
            cx = (w - (x1 - x0) * s) / 2 - x0 * s
            cy = (h - (y1 - y0) * t) / 2 - y0 * t
            for dx, dy in itertools.product(range(-30, 31, 10), repeat=2):
                f = (s, t, cx + dx, cy + dy)
                sc = score(pts, lab, cells, site['s'], f, 7)
                if sc > best[0]:
                    best = (sc, f)
    for _ in range(3):
        sc, (s, t, ox, oy) = best
        for d in itertools.product((-.02, 0, .02), (-.02, 0, .02), (-2, 0, 2), (-2, 0, 2)):
            f = (s + d[0], t + d[1], ox + d[2], oy + d[3])
            c = score(pts, lab, cells, site['s'], f, 2)
            if c > best[0]:
                best = (c, f)
    return best


def main(d):
    areas = json.load(open(os.path.join(d, 'areas.json'), encoding='utf-8'))
    maps = json.load(open(os.path.join(d, 'tracker', 'maps.json'), encoding='utf-8'))['maps']
    picks = {}                                  # room id -> (overlap, name)
    for m in maps:
        k = FLOOR.get(m['file'])
        if not m['ids'] or k not in areas:
            continue
        site = areas[k]
        lab = label(site)
        pts = shapes(m, d)
        sc, (s, t, ox, oy) = best_fit(pts, site, lab)
        w, h = site['s']
        print(f"floor {m['file']}: {k}, fit {sc:.2f}")
        for ri, room in enumerate(pts):
            votes, n = {}, len(room)
            for xx, yy in room:
                X, Y = int(xx * s + ox), int(yy * t + oy)
                if 0 <= X <= w and 0 <= Y <= h and lab[Y][X] >= 0:
                    votes[lab[Y][X]] = votes.get(lab[Y][X], 0) + 1
            if not votes:
                continue
            ranked = sorted(votes.items(), key=lambda v: -v[1])
            a, c = ranked[0]
            name = re.sub(r' (\dF|B\d)$', '', site['a'][a][0])     # the plate shows the floor
            other = f", then {site['a'][ranked[1][0]][0]} ({ranked[1][1] / n:.2f})" if len(ranked) > 1 else ''
            for st, rm, e in m['ids']:
                if e != ri:
                    continue
                rid = f"{st + 1:X}{rm:02X}"
                print(f"  {rid}  {name}  ({c / n:.2f}{other})")
                if rid not in picks or c / n > picks[rid][0]:
                    picks[rid] = (c / n, name)
    names = {rid: n for rid, (_, n) in sorted(picks.items())}
    fix = os.path.join(d, 'fix.json')
    if os.path.isfile(fix):
        for rid, n in json.load(open(fix, encoding='utf-8')).items():
            if n:
                names[rid.upper()] = n
            else:
                names.pop(rid.upper(), None)
    json.dump({'names': names}, open(os.path.join(d, 'names.json'), 'w', encoding='utf-8'), indent=1, ensure_ascii=False)
    print(f"{len(names)} rooms named -> {os.path.join(d, 'names.json')}")


if __name__ == '__main__':
    main(sys.argv[1] if len(sys.argv) > 1 else 'build/names')
