import json
import os
import subprocess
import sys
from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = sys.argv[1] if len(sys.argv) > 1 else os.path.join(HERE, 'sprites')
FONTS = os.path.join(HERE, '..', '..', 'app', 'src', 'main', 'res', 'font')
HOLD, GAP = 8, 6
SPEEDS = ((1, 'real speed'), (4, '4x slower'))

with open(f'{OUT}/sprites.json') as file:
    sheet = json.load(file)
info = sheet['sprites']
SCREEN = tuple(sheet['screen'])
images = {}


def font(weight, size):
    return ImageFont.truetype(os.path.join(FONTS, f'titillium_web_{weight}.ttf'), size)


def load(names):
    images.update({n: Image.open(f"{OUT}/{info[n]['file']}").convert('RGBA') for n in names})
    return images


def ground(name):
    return Image.open(f'{OUT}/{name}').convert('RGBA').resize(SCREEN, Image.LANCZOS)


def frame(name, index):
    c = info[name]
    return images[name].crop((index * c['frameW'], 0, (index + 1) * c['frameW'], c['frameH']))


def timeline(names):
    shots = []
    for name in names:
        c = info[name]
        shots += [(name, i) for i in c['press'] + [c['held']] * HOLD + c['release']] + [None] * GAP
    return shots


def film(path, names, size, picture, note_at, note_size):
    note_font = font('semibold', note_size)
    cache = {}
    with subprocess.Popen(['ffmpeg', '-y', '-loglevel', 'error', '-f', 'rawvideo', '-pix_fmt', 'rgb24', '-s', f'{size[0]}x{size[1]}',
                           '-r', '60', '-i', '-', '-c:v', 'libx264', '-preset', 'slow', '-crf', '15', '-pix_fmt', 'yuv420p',
                           '-movflags', '+faststart', path], stdin=subprocess.PIPE) as encoder:
        for slow, note in SPEEDS:
            for shot in timeline(names):
                if (shot, note) not in cache:
                    canvas = picture(shot)
                    ImageDraw.Draw(canvas).text(note_at, note, font=note_font, fill='#FFE6C0', stroke_width=3, stroke_fill='#141314',
                                                anchor='mm')
                    cache[shot, note] = canvas.tobytes()
                for _ in range(slow):
                    encoder.stdin.write(cache[shot, note])
    if encoder.returncode:
        raise subprocess.CalledProcessError(encoder.returncode, encoder.args)


def webp(names):
    os.makedirs(f'{OUT}/webp', exist_ok=True)
    packed = []
    for n in names:
        source, target = f"{OUT}/{info[n]['file']}", f"{OUT}/webp/{info[n]['file'][:-4]}.webp"
        subprocess.run(['cwebp', '-quiet', '-q', '90', '-alpha_q', '100', '-m', '6', '-sharp_yuv', source, '-o', target], check=True)
        packed.append(target)
    return packed
