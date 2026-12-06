#!/usr/bin/env python3
"""Draw Odyssey's chat source marks on Minecraft's pixel grid (one texel = one GUI pixel).

A bridged message's flag sits at the window's edge, where Wynncraft sets its own guild flag; its
wrapped lines get wynn_rail.png (not drawn here), tinted in the flag's colour.

Writes, under src/main/resources/assets/odyssey/textures/font/:
  discord_mark.png  the Discord flag: the 12x9 tab every bridged Discord line starts with
  discord_face.png  the same face alone, marking a quoted Discord original
  guild_flag.png    the same tab, blank and white, tinted per guild at runtime
  reply_spine.png   the reply arrow: rising from the middle of a reply's flag into its quote and
                    turning toward it at the quote's middle, as Discord's does (tinted)
  guild_initials.png  fixed-width 5x5 capitals and digits, in 5x6 cells (the last row empty) so
                      Minecraft's ascent can lift them to the middle of a guild flag
"""
import subprocess
from pathlib import Path

OUT = Path("src/main/resources/assets/odyssey/textures/font")
FLAG = ["oooooooo....", "ooooooooo...", "oooooooooo..", "ooooooooooo.", "oooooooooooo",
        "ooooooooooo.", "oooooooooo..", "ooooooooo...", "oooooooo...."]
FACE = [".#...#.", ".#####.", "#######", "#.###.#", "#######", "##...##", ".#...#."]
# A deep, quiet blurple with a soft face; the reply spine is tinted the same fill at runtime.
DISCORD_FILL, DISCORD_INK = "#454E8F", "#AEB4DF"
# Drawn in the flag's own columns: 2px wide, it rises from the middle of the flag's square body
# (columns 3-4), rounds its corner, and runs at rows 3-4, the middle of the quote's head, to where
# the flag's tip ends.
SPINE = ["............", "............", "............", ".....#######", "....########",
         "...##.......", "...##.......", "...##.......", "...##......."]
# Every glyph spans all five columns so each initial advances exactly 6px.
INITIALS = {
    "A": [".###.", "#...#", "#####", "#...#", "#...#"], "B": ["####.", "#...#", "####.", "#...#", "####."],
    "C": [".####", "#....", "#....", "#....", ".####"], "D": ["####.", "#...#", "#...#", "#...#", "####."],
    "E": ["#####", "#....", "####.", "#....", "#####"], "F": ["#####", "#....", "####.", "#....", "#...."],
    "G": [".####", "#....", "#..##", "#...#", ".####"], "H": ["#...#", "#...#", "#####", "#...#", "#...#"],
    "I": ["#####", "..#..", "..#..", "..#..", "#####"], "J": ["#####", "...#.", "...#.", "#..#.", ".##.."],
    "K": ["#...#", "#..#.", "###..", "#..#.", "#...#"], "L": ["#....", "#....", "#....", "#....", "#####"],
    "M": ["#...#", "##.##", "#.#.#", "#...#", "#...#"], "N": ["#...#", "##..#", "#.#.#", "#..##", "#...#"],
    "O": [".###.", "#...#", "#...#", "#...#", ".###."], "P": ["####.", "#...#", "####.", "#....", "#...."],
    "Q": [".###.", "#...#", "#.#.#", "#..#.", ".##.#"], "R": ["####.", "#...#", "####.", "#..#.", "#...#"],
    "S": [".####", "#....", ".###.", "....#", "####."], "T": ["#####", "..#..", "..#..", "..#..", "..#.."],
    "U": ["#...#", "#...#", "#...#", "#...#", ".###."], "V": ["#...#", "#...#", "#...#", ".#.#.", "..#.."],
    "W": ["#...#", "#...#", "#.#.#", "##.##", "#...#"], "X": ["#...#", ".#.#.", "..#..", ".#.#.", "#...#"],
    "Y": ["#...#", ".#.#.", "..#..", "..#..", "..#.."], "Z": ["#####", "...#.", "..#..", ".#...", "#####"],
    "0": [".###.", "#..##", "#.#.#", "##..#", ".###."], "1": ["..#..", ".##..", "..#..", "..#..", "#####"],
    "2": ["####.", "....#", ".###.", "#....", "#####"], "3": ["####.", "....#", ".###.", "....#", "####."],
    "4": ["#..#.", "#..#.", "#####", "...#.", "...#."], "5": ["#####", "#....", "####.", "....#", "####."],
    "6": [".###.", "#....", "####.", "#...#", ".###."], "7": ["#####", "....#", "...#.", "..#..", "..#.."],
    "8": [".###.", "#...#", ".###.", "#...#", ".###."], "9": [".###.", "#...#", ".####", "....#", ".###."],
}
ORDER = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"


def draw(path: Path, width: int, height: int, pixels: dict) -> None:
    args = ["magick", "-size", f"{width}x{height}", "xc:none"]
    for (x, y), color in pixels.items():
        args += ["-fill", color, "-draw", f"point {x},{y}"]
    subprocess.run(args + ["-define", "png:color-type=6", str(path)], check=True)


def cells(rows, ox=0, oy=0):
    return {(x + ox, y + oy) for y, row in enumerate(rows) for x, c in enumerate(row) if c in "#o"}


face = cells(FACE, 1, 1)
draw(OUT / "discord_mark.png", 12, 9, {p: DISCORD_INK if p in face else DISCORD_FILL for p in cells(FLAG)})
draw(OUT / "discord_face.png", 7, 7, {p: "#FFFFFF" for p in cells(FACE)})
draw(OUT / "guild_flag.png", 12, 9, {p: "#FFFFFF" for p in cells(FLAG)})
draw(OUT / "reply_spine.png", 12, 9, {p: "#FFFFFF" for p in cells(SPINE)})
initials = {}
for i, char in enumerate(ORDER):
    initials.update({p: "#FFFFFF" for p in cells(INITIALS[char], (i % 18) * 5, (i // 18) * 6)})
draw(OUT / "guild_initials.png", 90, 12, initials)
