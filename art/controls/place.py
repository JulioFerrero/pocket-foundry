import os
from PIL import Image, ImageDraw
import preview
from preview import HERE, OUT, SCREEN, info, frame

VIDEO = (1920, 872)
NOTE = (VIDEO[0] // 2, VIDEO[1] - 40)
LAYOUT = [
    ('stick-base', ['stick-knob'], 0.10, 0.70), ('dpad-base', ['dpad-up'], 0.245, 0.88),
    ('wide-large-base', ['lb'], 0.075, 0.42), ('wide-small-base', ['lt'], 0.17, 0.42),
    ('wide-small-base', ['rb'], 0.83, 0.42), ('wide-large-base', ['rt'], 0.925, 0.42),
    ('small-base', ['l3'], 0.215, 0.56), ('small-base', ['r3'], 0.785, 0.56),
    ('small-base', ['view'], 0.4715, 0.18), ('small-base', ['menu'], 0.5285, 0.18),
    ('trackpad', [], 0.64, 0.74), ('face-base', ['a'], 0.885, 0.895), ('face-base', ['y'], 0.885, 0.635),
    ('face-base', ['x'], 0.827, 0.765), ('face-base', ['b'], 0.943, 0.765),
]
ORDER = ['a', 'b', 'x', 'y', 'dpad-up', 'dpad-right', 'dpad-down', 'dpad-left', 'dpad-up-right', 'lb', 'lt', 'rb', 'rt', 'l3', 'r3', 'view', 'menu', 'stick-knob']

images = preview.load(info)


def draw(canvas, layout, state):
    for base, caps, x, y in layout:
        c = info[base]
        canvas.alpha_composite(images[base], (round(x - c['cx']), round(y - c['cy'])))
    for base, caps, x, y in layout:
        for cap in caps:
            shown, index = state.get(cap, (cap, 0))
            c = info[shown]
            canvas.alpha_composite(frame(shown, index), (round(x + c['offsetX'] - c['cx']), round(y + c['offsetY'] - c['cy'])))
    return canvas


def film(path, ground, layout, order):
    def picture(shot):
        state = {'dpad-up' if shot[0].startswith('dpad') else shot[0]: shot} if shot else {}
        return draw(ground.copy(), layout, state).resize(VIDEO, Image.LANCZOS).convert('RGB')
    preview.film(path, order, VIDEO, picture, NOTE, 26)


place = [(base, caps, x * SCREEN[0], y * SCREEN[1]) for base, caps, x, y in LAYOUT]
calm, busy = preview.ground('ground.png'), preview.ground('ground-busy.png')
for back, picture in ((calm, 'layout.png'), (busy, 'layout-busy.png')):
    draw(back.copy(), place, {}).resize(VIDEO, Image.LANCZOS).convert('RGB').save(f'{HERE}/{picture}')
film(f'{HERE}/press.mp4', busy, place, ORDER)

ZOOM = 1.3
part = (round(VIDEO[0] / ZOOM), round(VIDEO[1] / ZOOM))
near = [('face-base', ['y'], 300, 150), ('face-base', ['x'], 120, 330), ('face-base', ['b'], 480, 330), ('face-base', ['a'], 300, 510),
        ('stick-base', ['stick-knob'], 840, 250), ('dpad-base', ['dpad-up'], 1270, 190),
        ('wide-large-base', ['lb'], 1280, 470), ('small-base', ['view'], 760, 560), ('wide-small-base', ['lt'], 980, 560)]
film(f'{HERE}/press-closeup.mp4', busy.crop((500, 300, 500 + part[0], 300 + part[1])), near,
     ['a', 'b', 'dpad-up', 'dpad-right', 'dpad-down-left', 'lb', 'lt', 'view', 'stick-knob'])

font = preview.font('semibold', 26)
cells = [n for n in info if 'frames' not in info[n]] + [n for n in info if 'frames' in info[n]]
WIDE, PAD_, LABEL = 3300, 16, 36
spots, x, y, tall = [], PAD_, PAD_, 0
for n in cells:
    w, h = images[n].size
    if x + w + PAD_ > WIDE and x > PAD_:
        x, y, tall = PAD_, y + tall + LABEL + PAD_, 0
    spots.append((n, x, y))
    x, tall = x + w + PAD_, max(tall, h)
sheet = Image.new('RGBA', (WIDE, y + tall + LABEL + PAD_))
pen = ImageDraw.Draw(sheet)
for i in range(0, sheet.width, 24):
    for j in range(0, sheet.height, 24):
        pen.rectangle((i, j, i + 23, j + 23), fill='#8a8a8a' if (i // 24 + j // 24) % 2 else '#b4b4b4')
for n, x, y in spots:
    sheet.alpha_composite(images[n], (x, y))
    c = info[n]
    label = f"{n}  {c['frames']} x {c['frameW']}x{c['frameH']}" if 'frames' in c else f"{n}  {c['w']}x{c['h']}"
    pen.text((x, y + images[n].height + 2), label, font=font, fill='#101010')
sheet.convert('RGB').save(f'{HERE}/sheet.png')

packed = preview.webp(info)
png = sum(os.path.getsize(f"{OUT}/{c['file']}") for c in info.values())
webp = sum(os.path.getsize(p) for p in packed)
print(f'layout.png, layout-busy.png, sheet.png, press.mp4, press-closeup.mp4; {len(info)} sprites: PNG {png / 1024:.0f} KB, WebP {webp / 1024:.0f} KB')
