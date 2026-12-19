"""Bake original 24-unit line icons. Requires Pillow only when editing artwork."""
from math import cos, sin, pi
from pathlib import Path
from PIL import Image, ImageDraw

root = Path(__file__).resolve().parents[1] / 'src/main'
source = (root / 'java/com/elfmcys/ysm/client/gui/button/UiIcon.java').read_text()
names = source.split('enum UiIcon {')[1].split(';')[0].replace(' ', '').replace('\n', '').split(',')
assert len(names) <= 32
S = 8
atlas = Image.new('RGBA', (256, 128), (255, 255, 255, 0))


def line(*points):
    p = [(round(x*S), round(y*S)) for x, y in points]
    d.line(p, 255, 2*S, joint='curve')
    for x, y in p:
        d.ellipse((x-S, y-S, x+S-1, y+S-1), 255)


def box(x, y, w, h):
    d.rounded_rectangle((x*S, y*S, (x+w)*S-1, (y+h)*S-1), 2*S, outline=255, width=2*S)


def arc(x, y, r, a=0, b=360):
    line(*[(x+r*cos(t*pi/180), y+r*sin(t*pi/180)) for t in range(a, b+1, 5)])


for i, name in enumerate(names):
    mask = Image.new('L', (24*S, 24*S))
    d = ImageDraw.Draw(mask)
    match name:
        case 'FOLDER':
            line((3, 17), (3, 6), (4, 5), (10, 5), (12, 7), (20, 7), (21, 8), (21, 18), (20, 19), (4, 19), (3, 17))
            line((3, 10), (21, 10))
        case 'DOWNLOAD':
            line((12, 3), (12, 15))
            line((7, 10), (12, 15), (17, 10))
            line((4, 15), (4, 19), (5, 20), (19, 20), (20, 19), (20, 15))
        case 'SETTINGS':
            for x, y in [(8, 6), (16, 12), (10, 18)]:
                line((3, y), (x-2, y))
                arc(x, y, 2)
                line((x+2, y), (21, y))
        case 'CLOSE':
            line((5, 5), (19, 19))
            line((19, 5), (5, 19))
        case 'ALL':
            for x in (3, 14):
                for y in (3, 14):
                    box(x, y, 7, 7)
        case 'AUTH':
            line((12, 2), (20, 5), (20, 12), (18, 17), (12, 22), (6, 17), (4, 12), (4, 5), (12, 2))
            line((8, 12), (11, 15), (16, 9))
        case 'STAR' | 'STARRED':
            p = [(12, 2), (15, 8), (22, 9), (17, 14), (18, 21), (12, 18), (6, 21), (7, 14), (2, 9), (9, 8)]
            line(*p, p[0])
            if name == 'STARRED':
                d.polygon([(x*S, y*S) for x, y in p], 255)
        case 'BACK':
            line((10, 5), (3, 12), (10, 19))
            line((3, 12), (21, 12))
        case 'LEFT' | 'RIGHT':
            a, b = (15, 8) if name == 'LEFT' else (9, 16)
            line((a, 5), (b, 12), (a, 19))
        case 'UP' | 'DOWN':
            a, b = (15, 8) if name == 'UP' else (9, 16)
            line((5, a), (12, b), (19, a))
        case 'IDS':
            for a in (8, 16):
                line((3, a), (21, a))
                line((a+2, 3), (a-2, 21))
        case 'DETAIL':
            line((2, 12), (6, 7), (9, 6), (15, 6), (18, 7), (22, 12), (18, 17), (15, 18), (9, 18), (6, 17), (2, 12))
            arc(12, 12, 3)
        case 'INFO':
            arc(12, 12, 9)
            line((12, 8), (12, 8))
            line((12, 12), (12, 16))
        case 'PREVIEW':
            line((12, 2), (21, 7), (21, 17), (12, 22), (3, 17), (3, 7), (12, 2))
            line((3, 7), (12, 12), (21, 7))
            line((12, 12), (12, 22))
        case 'CHECK': line((4, 12), (10, 18), (20, 6))
        case 'STOP': box(5, 5, 14, 14)
        case 'RESET':
            arc(12, 12, 8, -145, 155)
            line((5, 3), (5, 9), (11, 9))
        case 'GROUND':
            line((2, 10), (12, 4), (22, 10), (12, 16), (2, 10))
            line((2, 15), (12, 21), (22, 15))
        case _: raise ValueError(name)
    tile = Image.new('RGBA', (24, 24), 'white')
    tile.putalpha(mask.resize(tile.size, Image.Resampling.LANCZOS))
    atlas.paste(tile, (i % 8 * 32 + 4, i // 8 * 32 + 4))
atlas.save(root / 'resources/assets/ysm/texture/ui/actions.png')
