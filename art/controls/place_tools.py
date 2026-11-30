import glob
import math
import os
from PIL import Image, ImageDraw
import preview
from preview import HERE, OUT, info, sheet, frame

bar = sheet['toolbar']
mine = [n for n in info if n.startswith(('tool', 'fps'))]
images = preview.load(mine)
PLAY = ['adjust', 'keyboard', 'hide']
EDIT = ['add', 'remove', 'smaller', 'bigger', 'opacity', 'reset', 'done']
SIZE = (1600, 400)
ground = preview.ground('ground-busy.png')


def row(canvas, tools, centre_x, top, state):
    left, middle, right = (images[bar[k]] for k in ('left', 'middle', 'right'))
    x = round(centre_x - len(tools) * bar['keyPitch'] / 2 - bar['panelEnd'] - bar['panelLeft'])
    y = round(top - bar['panelTop'])
    at = x
    for piece in [left] + [middle] * (len(tools) - 1) + [right]:
        canvas.alpha_composite(piece, (at, y))
        at += piece.width
    for i, tool in enumerate(tools):
        c = info[f'tool-{tool}']
        canvas.alpha_composite(frame(f'tool-{tool}', state.get(tool, 0)),
                               (round(x + bar['firstKeyX'] + i * bar['keyPitch'] - c['cx']), round(y + bar['keyY'] - c['cy'])))


def toolbars(state):
    canvas = ground.crop((784, 0, 784 + SIZE[0], SIZE[1]))
    row(canvas, PLAY, 800, 36, state)
    row(canvas, EDIT, 800, 220, state)
    return canvas


held = info['tool-add']['held']
toolbars({'keyboard': held, 'add': held}).convert('RGB').save(f'{HERE}/toolbar-preview.png')
preview.film(f'{HERE}/toolbar-press.mp4', [f'tool-{tool}' for tool in PLAY + EDIT], SIZE,
             lambda shot: toolbars({shot[0].removeprefix('tool-'): shot[1]} if shot else {}).convert('RGB'), (800, 376), 24)

c = info['fps-panel']
panel = images['fps-panel'].copy()
pen = ImageDraw.Draw(panel)
t, g = c['text'], c['graph']
pen.text((t['numberRight'], t['numberBaseline']), '60', font=preview.font('bold', t['numberSize']), fill='#FFFFFF', anchor='rs')
pen.text((t['numberRight'], t['unitBaseline']), 'FPS', font=preview.font('semibold', t['unitSize']), fill='#C9C0B4', anchor='rs')
pen.line((g['x'], g['y'] + g['h'], g['x'] + g['w'], g['y'] + g['h']), fill='#41404099', width=3)
points = []
for i in range(80):
    dip = 0.5 * math.exp(-((i - 52) / 5) ** 2) + 0.18 * math.exp(-((i - 20) / 3) ** 2)
    points.append((g['x'] + g['w'] * i / 79, g['y'] + g['h'] * (0.14 + dip + 0.03 * math.sin(i * 1.7))))
pen.line(points, fill='#5EB663', width=5, joint='curve')
both = Image.new('RGBA', (panel.width * 2 + 120, panel.height + 80))
tile = ground.crop((300, 500, 300 + both.width, 500 + both.height))
bare = panel.copy()
panel.alpha_composite(images['fps-glass'])
tile.alpha_composite(bare, (40, 40))
tile.alpha_composite(panel, (80 + panel.width, 40))
small = panel.resize((panel.width // 2, panel.height // 2), Image.LANCZOS)
out = Image.new('RGBA', (tile.width, tile.height + small.height + 40))
out.paste(tile, (0, 0))
under = ground.crop((300, 500 + tile.height, 300 + tile.width, 500 + out.height))
under.alpha_composite(small, (40, 20))
out.paste(under, (0, tile.height))
out.convert('RGB').save(f'{HERE}/fps-preview.png')

new = sum(os.path.getsize(p) for p in preview.webp(mine))
total = sum(os.path.getsize(f) for f in glob.glob(f'{OUT}/webp/*.webp'))
print(f'toolbar-preview.png, fps-preview.png, toolbar-press.mp4; {len(mine)} sprites: WebP {new / 1024:.0f} KB; all of webp/: {total / 1024:.0f} KB')
