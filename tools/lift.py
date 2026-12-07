"""Lift the user's own GOG Resident Evil 2 exe (LeonU.exe or ClaireU.exe) to C with pcrecomp.

Usage: python tools/lift.py [--claire] [game_dir]
  --claire     ClaireU.exe into gen/claire/ instead of LeonU.exe into gen/leon/
  game_dir     default: C:/Program Files/GOG Galaxy/Games/Resident Evil 2

pcrecomp: this project's own patched copy in build/pcrecomp, made by tools/pcrecomp.sh from the
checkout in dev-tools/pcrecomp (PCRECOMP overrides it); the checkout is left as it is.

Writes gen/<game>/pe.json, functions.json, import_stubs.c and c/*.c (git-ignored: the output is
derived from the game and is never committed or shared). Run it with the project's venv
(capstone + pefile installed): .venv/Scripts/python.exe tools/lift.py
"""
import hashlib
import os
import subprocess
import sys

HERE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CLAIRE = '--claire' in sys.argv[1:]
ARGS = [a for a in sys.argv[1:] if a != '--claire']
GAME = ARGS[0] if ARGS else r'C:/Program Files/GOG Galaxy/Games/Resident Evil 2'
# The GOG build this project was checked against (docs/feasibility.md): both exes have this size.
GOG_SIZE_OF_IMAGE = 0x5AB000
# Functions reached only through pointer tables in the game's data, which pcrecomp's scan
# misses (patches/pcrecomp-0005-lift-seeds.patch adds --seed). Unlifted, a call to one does
# nothing ("ICALL: unresolved VA" in re2.log).
LEON_SEEDS = []
CLAIRE_SEEDS = [0x512110]   # a startup initialiser, called through the CRT's table from 0x515700


def find_bash():
    for c in (r'C:/Program Files/Git/bin/bash.exe', r'C:/Program Files/Git/usr/bin/bash.exe', 'bash', 'sh'):
        if os.path.isabs(c) and not os.path.isfile(c):
            continue
        return c
    return 'sh'


def main():
    name = 'ClaireU.exe' if CLAIRE else 'LeonU.exe'
    exe = os.path.join(GAME, name)
    seeds = CLAIRE_SEEDS if CLAIRE else LEON_SEEDS
    data = open(exe, 'rb').read()
    pe = int.from_bytes(data[0x3C:0x40], 'little')
    size_of_image = int.from_bytes(data[pe + 0x50:pe + 0x54], 'little')
    print(f'{exe}\n  sha256 {hashlib.sha256(data).hexdigest()}  SizeOfImage {size_of_image:#x}')
    if data[:2] != b'MZ' or int.from_bytes(data[pe + 4:pe + 6], 'little') != 0x14C:
        sys.exit('Not a 32-bit Windows exe.')
    if size_of_image != GOG_SIZE_OF_IMAGE:
        sys.exit('Not the GOG build this project supports.')
    pcrecomp = subprocess.run([find_bash(), os.path.join(HERE, 'tools', 'pcrecomp.sh')],
                              check=True, capture_output=True, text=True).stdout.strip().splitlines()[-1]
    gen = os.path.join(HERE, 'gen', 'claire' if CLAIRE else 'leon')
    os.makedirs(gen, exist_ok=True)
    # The app's setup screen only accepts this exact exe (the build's library is made from it).
    with open(os.path.join(gen, 'exe.sha256'), 'w') as f:
        f.write(hashlib.sha256(data).hexdigest() + '\n')
    subprocess.run([sys.executable, '-m', 'tools', exe, '--all',
                    '--output', os.path.join(gen, 'c'),
                    '--pe-json', os.path.join(gen, 'pe.json'),
                    '--functions-json', os.path.join(gen, 'functions.json'),
                    '--stubs', os.path.join(gen, 'import_stubs.c')]
                   + [a for va in seeds for a in ('--seed', f'{va:x}')],
                   cwd=pcrecomp, check=True)


if __name__ == '__main__':
    main()
