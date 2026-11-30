# Two renders at a time run out of GPU memory.
import bpy
import bmesh
import json
import math
import os
import random
import sys
import zlib
from mathutils import Quaternion, Vector

ART = os.environ.get('PF_SITE_ART', os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..', '..', 'pocketfoundry-site', 'art'))
FONT = os.path.join(os.path.dirname(os.path.abspath(__file__)), '..', '..', 'app', 'src', 'main', 'res', 'font', 'titillium_web_bold.ttf')
sys.path.insert(0, ART)
import blender_kit as kit  # noqa: E402
import factory  # noqa: E402
from factory import box, lathe, group, inside, shape  # noqa: E402
from blender_kit import link  # noqa: E402

argv = sys.argv[sys.argv.index('--') + 1:] if '--' in sys.argv else []
HERE = os.path.dirname(os.path.abspath(__file__))
OUT = argv[argv.index('--out') + 1] if '--out' in argv else os.path.join(HERE, 'sprites')
ONLY = set(argv[argv.index('--only') + 1].split(',')) if '--only' in argv else None
SAMPLES = int(argv[argv.index('--samples') + 1]) if '--samples' in argv else 384
QUICK = '--quick' in argv
FPS = 60
PPM = 3150
SUN_TILT = 58
SUN_TURN = -160
SKY = 0.26
MARGIN_NEAR = 0.008
MARGIN_FAR = 0.030
os.makedirs(OUT, exist_ok=True)

scene = kit.start()

ground = bpy.data.objects.new('ground', bpy.data.meshes.new('ground'))
link(ground)
bm = bmesh.new()
bmesh.ops.create_grid(bm, x_segments=1, y_segments=1, size=2)
bm.to_mesh(ground.data)
bm.free()
ground.is_shadow_catcher = True

sun = bpy.data.lights.new('sun', 'SUN')
sun.energy = (1 - SKY) * math.pi / math.cos(math.radians(SUN_TILT))
sun.angle = math.radians(12)
sun_object = link(bpy.data.objects.new('sun', sun))
sun_object.rotation_euler = (math.radians(SUN_TILT), 0, math.radians(SUN_TURN))

world = bpy.data.worlds.new('even')
scene.world = world
world.use_nodes = True
world.node_tree.nodes['Background'].inputs['Color'].default_value = (1, 1, 1, 1)
world.node_tree.nodes['Background'].inputs['Strength'].default_value = SKY

SOFTBOX = float(os.environ.get('PF_SOFTBOX', '0.5'))
softbox = bpy.data.objects.new('softbox', bpy.data.meshes.new('softbox'))
link(softbox)
bm = bmesh.new()
bmesh.ops.create_grid(bm, x_segments=1, y_segments=1, size=0.55)
bm.to_mesh(softbox.data)
bm.free()
softbox.location = (0, 0.25, 6)
lit = bpy.data.materials.new('softbox')
lit.use_nodes = True
lit.node_tree.nodes.remove(lit.node_tree.nodes['Principled BSDF'])
emit = lit.node_tree.nodes.new('ShaderNodeEmission')
emit.inputs['Strength'].default_value = SOFTBOX
lit.node_tree.links.new(emit.outputs[0], lit.node_tree.nodes['Material Output'].inputs['Surface'])
softbox.data.materials.append(lit)
softbox.visible_camera = False
softbox.visible_diffuse = False
softbox.visible_shadow = False

camera_data = bpy.data.cameras.new('camera')
camera_data.type = 'ORTHO'
camera = link(bpy.data.objects.new('camera', camera_data))
scene.camera = camera

kit.cycles(SAMPLES, 100, 100, 100)
scene.render.film_transparent = True
scene.render.image_settings.color_mode = 'RGBA'
scene.view_settings.view_transform = 'Standard'
scene.view_settings.look = 'None'
scene.view_settings.exposure = 0.0
scene.cycles.filter_width = 1.3

font = bpy.data.fonts.load(FONT)


def circle(cx, cy, r):
    return lambda x, y: math.hypot(x - cx, y - cy) - r


def rbox(cx, cy, half_w, half_h, r, turn=0.0):
    c, s = math.cos(math.radians(turn)), math.sin(math.radians(turn))

    def distance(x, y):
        x, y = x - cx, y - cy
        x, y = x * c + y * s, -x * s + y * c
        qx, qy = abs(x) - half_w + r, abs(y) - half_h + r
        return math.hypot(max(qx, 0), max(qy, 0)) + min(max(qx, qy), 0) - r
    return distance


def union(*shapes, blend=0.0):
    def distance(x, y):
        d = shapes[0](x, y)
        for other in shapes[1:]:
            e = other(x, y)
            if blend > 0:
                h = max(blend - abs(d - e), 0) / blend
                d = min(d, e) - h * h * blend / 4
            else:
                d = min(d, e)
        return d
    return distance


def outline(sdf, reach=0.2):
    def radius(angle, inset=0.0):
        dx, dy = math.cos(angle), math.sin(angle)
        low, high = 0.0, reach
        for _ in range(26):
            mid = (low + high) / 2
            if sdf(dx * mid, dy * mid) + inset < 0:
                low = mid
            else:
                high = mid
        return low
    return radius


def letters(text, location, size, material, extrude=0.0006, keyline=None, grow=0.0009, squeeze=1.0):
    made = []
    for offset, mat, depth in ((grow, keyline, extrude * 0.45), (0.0, material, extrude)):
        if mat is None:
            continue
        curve = bpy.data.curves.new('letters', 'FONT')
        curve.body = text
        curve.font = font
        curve.size = size
        curve.extrude = depth
        curve.offset = offset
        curve.align_x = 'CENTER'
        curve.align_y = 'CENTER'
        curve.bevel_depth = depth * 0.25 if offset == 0 else 0
        curve.materials.append(mat)
        obj = link(bpy.data.objects.new('letters', curve))
        obj.parent = factory._parent[-1]
        obj.location = Vector(location) + Vector((0, 0, depth))
        obj.scale = (squeeze, 1, 1)
        made.append(obj)
    return made


RND = random.Random(1)


def polar(radius, degrees, z=0.0):
    a = math.radians(degrees)
    return Vector((math.cos(a) * radius, math.sin(a) * radius, z))


def round_(radius):
    return lambda angle, inset=0.0: radius - inset


def sweep(rings, location, material, count=256, bottom=True, top=True):
    mesh = bpy.data.meshes.new('sweep')
    bm = bmesh.new()
    worn = bm.verts.layers.float.new('wear')
    made = []
    for ring_ in rings:
        shape_, inset, height = ring_[:3]
        row = []
        for i in range(count):
            a = i / count * math.tau
            r = shape_(a, inset) if callable(shape_) else shape_ - inset
            v = bm.verts.new((math.cos(a) * r, math.sin(a) * r, height))
            v[worn] = ring_[3] if len(ring_) > 3 else 0.0
            row.append(v)
        made.append(row)
    for lower, upper in zip(made, made[1:]):
        for i in range(count):
            bm.faces.new((lower[i], lower[(i + 1) % count], upper[(i + 1) % count], upper[i]))
    ends = ([(made[0], rings[0][2])] if bottom else []) + ([(made[-1], rings[-1][2])] if top else [])
    for row, height in ends:
        middle = bm.verts.new((0, 0, height))
        for i in range(count):
            bm.faces.new((row[i], row[(i + 1) % count], middle))
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces[:])
    bm.to_mesh(mesh)
    bm.free()
    return factory._place(bpy.data.objects.new('sweep', mesh), material, location, sharp=35)


def rounded(outline_, top, radius, steps=6):
    rings = [(outline_, radius * (1 - math.cos(k / steps * math.pi / 2)), top - radius + radius * math.sin(k / steps * math.pi / 2), 1.0)
             for k in range(1, steps + 1)]
    return rings + [(outline_, radius + 0.0003, top, 0.25)]


def linear(code):
    srgb = [int(code[i:i + 2], 16) / 255 for i in (1, 3, 5)]
    return tuple(c / 12.92 if c <= 0.04045 else ((c + 0.055) / 1.055) ** 2.4 for c in srgb)


def lerp(a, b, t):
    return tuple(p + (q - p) * t for p, q in zip(a, b))


def plastic(name, colour, rough=0.55, spec=0.5, worn=None, polish=0.0, reach=0.02, alpha=1.0, coat=0.0, grain=1.0, even=False):
    material = bpy.data.materials.new(name)
    material.use_nodes = True
    nodes, links = material.node_tree.nodes, material.node_tree.links
    bsdf = nodes['Principled BSDF']

    def wire(socket, value):
        if isinstance(value, bpy.types.NodeSocket):
            links.new(value, socket)
        else:
            socket.default_value = (*value, 1) if isinstance(value, tuple) and len(value) == 3 else value

    def calc(operation, a, b=0.0, clamp=False):
        n = nodes.new('ShaderNodeMath')
        n.operation, n.use_clamp = operation, clamp
        wire(n.inputs[0], a)
        wire(n.inputs[1], b)
        return n.outputs[0]

    def ramp(value, low, high, to_low=0.0, to_high=1.0):
        n = nodes.new('ShaderNodeMapRange')
        n.interpolation_type = 'SMOOTHSTEP'
        wire(n.inputs[0], value)
        for i, v in enumerate((low, high, to_low, to_high)):
            n.inputs[i + 1].default_value = v
        return n.outputs[0]

    def blend(factor, a, b):
        n = nodes.new('ShaderNodeMix')
        n.data_type = 'RGBA'
        wire(n.inputs[0], factor)
        wire(n.inputs[6], a)
        wire(n.inputs[7], b)
        return n.outputs[2]

    coord = nodes.new('ShaderNodeTexCoord').outputs['Object']

    def noise(scale, detail, vector=coord):
        n = nodes.new('ShaderNodeTexNoise')
        wire(n.inputs['Vector'], vector)
        n.inputs['Scale'].default_value = scale
        n.inputs['Detail'].default_value = detail
        return n.outputs[0]

    smudge = noise(55, 3)
    stretch = nodes.new('ShaderNodeMapping')
    wire(stretch.inputs['Vector'], coord)
    stretch.inputs['Rotation'].default_value = (0, 0, 0.5)
    stretch.inputs['Scale'].default_value = (2400, 55, 2400)
    scratch = ramp(noise(1, 0, stretch.outputs[0]), 0.80, 0.83)
    if even:
        smudge, scratch = 0.5, 0.0
    rubbed = nodes.new('ShaderNodeAttribute')
    rubbed.attribute_name = 'wear'
    wear = calc('MULTIPLY', rubbed.outputs[2], ramp(noise(380, 2), 0.35, 0.65, 0.3, 1.0))
    roughness = calc('ADD', rough - 0.07, calc('MULTIPLY', smudge, 0.14))
    roughness = calc('SUBTRACT', roughness, calc('MULTIPLY', wear, 0.20))
    roughness = calc('SUBTRACT', roughness, calc('MULTIPLY', scratch, 0.16))
    if polish:
        flat = nodes.new('ShaderNodeVectorMath')
        flat.operation = 'MULTIPLY'
        wire(flat.inputs[0], coord)
        flat.inputs[1].default_value = (1, 1, 0)
        away = nodes.new('ShaderNodeVectorMath')
        away.operation = 'LENGTH'
        wire(away.inputs[0], flat.outputs[0])
        thumb = calc('MULTIPLY', ramp(away.outputs[1], reach * 0.15, reach, 1.0, 0.0), ramp(smudge, 0.25, 0.6, 0.55, 1.0))
        roughness = calc('SUBTRACT', roughness, calc('MULTIPLY', thumb, polish))
    roughness = calc('MAXIMUM', roughness, 0.12)
    shade = blend(smudge, tuple(c * 0.97 for c in colour), tuple(c * 1.03 for c in colour))
    if worn:
        shade = blend(calc('MULTIPLY', wear, 0.40), shade, worn)
    wire(bsdf.inputs['Base Color'], shade)
    wire(bsdf.inputs['Roughness'], roughness)
    bsdf.inputs['Specular IOR Level'].default_value = spec
    bsdf.inputs['Coat Weight'].default_value = coat
    bsdf.inputs['Coat Roughness'].default_value = 0.18
    bsdf.inputs['Alpha'].default_value = alpha
    if grain:
        bump = nodes.new('ShaderNodeBump')
        bump.inputs['Strength'].default_value = 0.30 * grain
        bump.inputs['Distance'].default_value = 0.00004
        wire(bump.inputs['Height'], noise(1500, 2))
        links.new(bump.outputs[0], bsdf.inputs['Normal'])
    return material


def glow_paint(amount):
    material = bpy.data.materials.new('glow')
    material.use_nodes = True
    nodes, links = material.node_tree.nodes, material.node_tree.links
    nodes.remove(nodes['Principled BSDF'])
    fade = nodes.new('ShaderNodeAttribute')
    fade.attribute_name = 'wear'
    power = nodes.new('ShaderNodeMath')
    power.operation = 'POWER'
    links.new(fade.outputs[2], power.inputs[0])
    power.inputs[1].default_value = 1.5
    strength = nodes.new('ShaderNodeMath')
    strength.operation = 'MULTIPLY'
    links.new(power.outputs[0], strength.inputs[0])
    strength.inputs[1].default_value = amount
    light = nodes.new('ShaderNodeEmission')
    light.inputs['Color'].default_value = (*linear('#F0BE72'), 1)
    light.inputs['Strength'].default_value = 1.15
    clear_ = nodes.new('ShaderNodeBsdfTransparent')
    mix = nodes.new('ShaderNodeMixShader')
    links.new(strength.outputs[0], mix.inputs[0])
    links.new(clear_.outputs[0], mix.inputs[1])
    links.new(light.outputs[0], mix.inputs[2])
    links.new(mix.outputs[0], nodes['Material Output'].inputs['Surface'])
    return material


PANEL = plastic('panel', linear('#313031'), rough=0.60, spec=0.35, worn=linear('#5E5C5D'))
EDGE = plastic('edge', linear('#141314'), rough=0.6, spec=0.3)
INSET = plastic('inset', linear('#242324'), rough=0.68, spec=0.3)
PANEL_EVEN = plastic('panel even', linear('#313031'), rough=0.60, spec=0.35, worn=linear('#5E5C5D'), even=True)
INSET_EVEN = plastic('inset even', linear('#242324'), rough=0.68, spec=0.3, even=True)
SCREEN = plastic('screen', linear('#0D0F10'), rough=0.22, spec=0.12, grain=0, even=True)
GLASS = plastic('smoked', linear('#1C1B1C'), rough=0.30, spec=0.5, alpha=0.70, grain=0)
LINE = plastic('line', linear('#8A8887'), rough=0.5, grain=0)
STUD = plastic('stud', linear('#414040'), rough=0.6, spec=0.35, worn=linear('#6E6C6C'))
INK = plastic('ink', linear('#050505'), rough=0.38, grain=0)
WHITE = plastic('white', linear('#F4F4F4'), rough=0.38, grain=0)
TONES = {
    'grey': ('#8E8E8E', '#E3E3E3'), 'green': ('#5EB663', '#95DF99'), 'red': ('#E8605A', '#F5A29E'),
    'orange': ('#E39C40', '#F7CC8F'), 'dark': ('#454445', '#8A8889'),
    'pearl': ('#C4C2BC', '#ECEAE5'), 'slate': ('#555452', '#8C8A86'),
}

TOP = 0.0050
WELL = 0.0018
SHELF = 0.0038
FLOOR_W = 0.0018
PROUD = 0.0050
TRAVEL = 0.0075
TAPER = 0.5
BEVEL = 0.0014
LINE_W = 0.0008


def cap_paint(tone, glow, reach):
    face, light = (linear(c) for c in TONES[tone])
    lit_face, lit_light = (linear(c) for c in TONES['orange'])
    return plastic(tone, lerp(face, lit_face, glow), rough=0.50, worn=lerp(light, lit_light, glow), polish=0.24, reach=reach,
                   coat=0.15)


def _ancestors(o):
    seen = []
    while o.parent:
        o = o.parent
        seen.append(o)
    return seen


def members(holder):
    return [o for o in bpy.data.objects if o == holder or holder in _ancestors(o)]


def clear(holder):
    for o in members(holder):
        bpy.data.objects.remove(o, do_unlink=True)


LENS = 0.16


class pose:
    def __init__(self, x=0.0, y=0.0, z=0.0, tilt=None):
        self.at, self.z, self.tilt = (x, y), z, tilt

    def __enter__(self):
        self.root = factory._parent[-1]
        self.holder = group('pose', location=(*self.at, self.z))
        if self.tilt:
            self.holder.rotation_mode = 'QUATERNION'
            self.holder.rotation_quaternion = Quaternion(self.tilt[0], math.radians(self.tilt[1]))
        factory._parent.append(self.holder)
        return self

    def __exit__(self, *_):
        factory._parent.pop()
        bpy.context.view_layer.update()
        graph = bpy.context.evaluated_depsgraph_get()
        cx, cy = self.at
        base = self.root.matrix_world.inverted()
        for old in members(self.holder):
            if old.type == 'EMPTY':
                continue
            mesh = bpy.data.meshes.new_from_object(old.evaluated_get(graph))
            mesh.transform(base @ old.matrix_world)
            for v in mesh.vertices:
                s = (LENS - TOP) / (LENS - v.co.z)
                v.co.x, v.co.y = (v.co.x - cx) * s, (v.co.y - cy) * s
            new = link(bpy.data.objects.new(old.name, mesh))
            new.parent = self.root
            new.location = (cx, cy, 0)
            for flag in ('visible_shadow', 'visible_diffuse', 'visible_glossy', 'visible_transmission'):
                setattr(new, flag, getattr(old, flag))
            bpy.data.objects.remove(old, do_unlink=True)
        bpy.data.objects.remove(self.holder, do_unlink=True)


def rim(outer, count):
    sweep([(outer, -LINE_W, 0), (outer, -LINE_W, TOP - 0.0012), (outer, 0.0004, TOP - 0.0012)], (0, 0, 0), EDGE, count, bottom=False, top=False)
    return [(outer, 0, 0), (outer, 0, TOP - 0.0010, 0.4)] + rounded(outer, TOP, 0.0010, 5)


def panel(outer, well, count=512, well_z=WELL):
    floor = sweep([(well, -0.0002, well_z)], (0, 0, 0), GLASS, count, bottom=False)
    floor.visible_shadow = floor.visible_diffuse = floor.visible_glossy = floor.visible_transmission = False
    depth = TOP - well_z
    slope = depth * 0.45
    rings = rim(outer, count) + [(well, -slope - 0.0006, TOP, 0.25), (well, -slope - 0.0002, TOP - 0.00005, 1.0),
                                 (well, -slope * 0.95, TOP - depth * 0.05, 1.0), (well, -slope * 0.86, TOP - depth * 0.14, 0.5), (well, 0, well_z)]
    return sweep(rings, (0, 0, 0), PANEL, count, bottom=False, top=False)


def socket(hole, lead, count=512, face=None, floor=None):
    def well(angle, inset=0.0):
        return hole(angle, inset - FLOOR_W)
    depth = TOP - SHELF
    slope = depth * 0.6
    rings = lead + [(well, -slope - 0.0006, TOP, 0.25), (well, -slope - 0.0002, TOP - 0.00005, 1.0),
                    (well, -slope * 0.9, TOP - depth * 0.1, 1.0), (well, 0, SHELF)]
    sweep(rings, (0, 0, 0), face or PANEL, count, bottom=False, top=False)
    sweep([(well, -0.0002, SHELF), (hole, -0.0005, SHELF, 0.3), (hole, -0.0002, SHELF - 0.00008, 1.0), (hole, 0, SHELF - 0.0004, 1.0),
           (hole, 0, 0.0003)], (0, 0, 0), floor or INSET, count, bottom=False, top=False)
    sweep([(hole, -0.001, 0.0003)], (0, 0, 0), EDGE, count, bottom=False)


def bezel(outer, hole, count=512):
    socket(hole, rim(outer, count), count)


def hole_of(outline_, clearance=0.0004):
    grow = TAPER * (TOP + PROUD - SHELF - BEVEL) + clearance
    return lambda angle, inset=0.0: outline_(angle, inset - grow)


def body(outline_, tone, glow, depth=0.018, crown=0.0, span=0.0, dish=None, reach=0.02, count=256, bottom=False):
    rings = [(outline_, -TAPER * (depth - BEVEL), -depth, 0.1), (outline_, 0, -BEVEL, 0.55)] + rounded(outline_, 0.0, BEVEL)
    if crown:
        rings += [(outline_, BEVEL + 0.0003 + f * span, crown * (1 - (1 - f) ** 2)) for f in (0.2, 0.4, 0.6, 0.8, 1.0)]
    if dish:
        edge, width, deep = dish
        rings += [(outline_, BEVEL + edge, 0, 0.5)]
        rings += [(outline_, BEVEL + edge + width * f, -deep * (0.5 - 0.5 * math.cos(math.pi * f))) for f in (0.15, 0.3, 0.5, 0.7, 0.85, 1.0)]
    sweep(rings, (0, 0, 0), cap_paint(tone, glow, reach), count, bottom=bottom)
    return rings[-1][2] + 0.00003


def halo(inner, edge, x, y, amount, z=None, count=256):
    z = TOP + 0.0003 if z is None else z
    ring_ = sweep([(inner, 0.0003, z, 0.5), (edge, 0.0006, z, 0.85), (edge, 0, z, 1.0), (edge, -0.0015, z, 0.8), (edge, -0.0030, z, 0.5),
                   (edge, -0.0050, z, 0.2), (edge, -0.0072, z, 0.0)], (x, y, 0), glow_paint(amount), count, bottom=False, top=False)
    ring_.visible_shadow = ring_.visible_diffuse = ring_.visible_glossy = False
    return ring_


def text(body_, x, y, z, size, material=INK):
    return letters(body_, (x, y, z), size, material, extrude=0.00010)


def arrow(x, y, z, turn, size, material=INK):
    points = [(size * 0.62, 0), (-size * 0.45, size * 0.72), (-size * 0.45, -size * 0.72)]
    c, s = math.cos(math.radians(turn)), math.sin(math.radians(turn))
    return shape([(px * c - py * s, px * s + py * c) for px, py in points], (x, y, z + 0.0001), material, normal=(0, 0, 1))


def button(outline_, p, glow, tone, draw, x=0.0, y=0.0, count=256, **shape_):
    with pose(x, y, TOP + PROUD - TRAVEL * p):
        draw(body(outline_, tone, glow, count=count, **shape_))
    if glow > 0.01:
        halo(outline_, hole_of(outline_), x, y, glow, count=count)


KNOB = round_(0.0240)


def stick_base():
    with pose():
        panel(round_(0.0640), round_(0.0505))
        lathe([(0.0346, WELL), (0.0346, WELL + 0.0002), (0.0332, WELL + 0.0002), (0.0332, WELL)], (0, 0, 0), LINE, segments=160, caps=False)
        for turn in (0, 90, 180, 270):
            with inside(group('mark', rotation=(0, 0, turn))):
                box((0.0052, 0.0016, 0.0002), (0.0584, 0, TOP + 0.0001), INSET, bevel=0)


def stick_knob(p, glow, letter='L'):
    with pose(0, 0, 0.0125 - 0.0045 * p):
        z = body(KNOB, 'grey', glow, depth=0.0060, dish=(0.0014, 0.0056, 0.0011), reach=0.020, bottom=True)
        if letter:
            text(letter, 0, 0, z, 0.0280)
    if glow > 0.01:
        foot_ = lambda angle, inset=0.0: KNOB(angle, inset - 0.0018)   # noqa: E731
        halo(foot_, foot_, 0, 0, glow, z=WELL + 0.0003)


PAD = (0.192, 0.110)


def trackpad():
    w, h, margin = PAD[0], PAD[1], 0.0075
    with pose():
        panel(outline(rbox(0, 0, w / 2 - LINE_W, h / 2 - LINE_W, 0.0034)), outline(rbox(0, 0, w / 2 - margin, h / 2 - margin, 0.0020)),
              count=2048, well_z=0.0008)
        for bw, bh in ((0.0240, 0.0016), (0.0016, 0.0240)):
            box((bw, bh, 0.0002), (0, 0, 0.0008 + 0.0001), LINE, bevel=0)


FACE = 0.0560
FACE_CAP = round_(FACE / 2 - 0.0085)
FACE_TONE = {'a': 'green', 'b': 'red', 'x': 'grey', 'y': 'grey'}


def face_base():
    with pose():
        bezel(round_(FACE / 2), hole_of(FACE_CAP), count=256)


def face_cap(name):
    r = FACE / 2 - 0.0085
    return lambda p, glow: button(FACE_CAP, p, glow, FACE_TONE[name], lambda z: text(name.upper(), 0, 0, z, r * 1.32),
                                  crown=0.0005, span=r - BEVEL - 0.0023, reach=r * 0.85)


DPAD = 0.0914
WAYS = {'right': 0, 'up-right': 45, 'up': 90, 'up-left': 135, 'left': 180, 'down-left': 225, 'down': 270, 'down-right': 315}
CROSS = outline(union(rbox(0, 0, 0.0112, 0.0335, 0.0022), rbox(0, 0, 0.0335, 0.0112, 0.0022), blend=0.0030))
ROCK, SINK = 9.0, 0.0022


def dpad_base():
    with pose():
        bezel(round_(DPAD / 2), hole_of(CROSS, 0.0016))


def dpad_cross(way):
    def build(p, glow):
        turn = math.radians(WAYS[way])
        with pose(0, 0, TOP + PROUD - SINK * p, tilt=(Vector((-math.sin(turn), math.cos(turn), 0)), ROCK * p)):
            z = body(CROSS, 'grey', glow, count=768, reach=0.012)
            for a in (0, 90, 180, 270):
                q = polar(0.0232, a)
                arrow(q.x, q.y, z, a, 0.0085)
            lathe([(0.0046, z), (0.0046, z + 0.0001), (0.0038, z + 0.0001), (0.0038, z)], (0, 0, 0), INK, segments=48, caps=False)
        if glow > 0.01:
            for a in (0, 90, 180, 270):
                near = math.cos(math.radians(a - WAYS[way]))
                if near > 0.5:
                    q = polar(0.0215, a)
                    arm = outline(rbox(0, 0, 0.0120, 0.0112, 0.0022, turn=a))
                    # Two halos in one plane speckle in the render.
                    halo(arm, hole_of(arm, 0.0016), q.x, q.y, glow * (1.0 if near > 0.9 else 0.8), z=TOP + 0.0003 + a * 1e-6)
    return build


def wide_key(half_w, half_h):
    return outline(rbox(0, 0, half_w - 0.0089, half_h - 0.0089, 0.0016))


def wide_base(half_w, half_h):
    with pose():
        bezel(outline(rbox(0, 0, half_w - LINE_W, half_h - LINE_W, 0.0030)), hole_of(wide_key(half_w, half_h)), count=1024)


def wide_cap(label, half_w, half_h, size):
    return lambda p, glow: button(wide_key(half_w, half_h), p, glow, 'grey', lambda z: text(label, 0, 0, z, size), count=1024,
                                  reach=half_h * 0.9)


SMALL = 0.0387
SMALL_CAP = round_(SMALL / 2 - 0.0080)


def small_base():
    with pose():
        bezel(round_(SMALL / 2), hole_of(SMALL_CAP), count=256)


def small_cap(kind):
    def build(p, glow):
        sign = plastic('sign', lerp(linear('#F4F4F4'), linear('#141314'), glow), rough=0.38, grain=0)

        def draw(z):
            z += 0.0001
            if kind == 'menu':
                for y in (-0.0038, 0, 0.0038):
                    box((0.0112, 0.0019, 0.0002), (0, y, z), sign, bevel=0)
            elif kind == 'view':
                def frame(cx, cy, lift):
                    for dx, dy, w, h in ((0, 0.0029, 0.0075, 0.0017), (0, -0.0029, 0.0075, 0.0017), (0.0029, 0, 0.0017, 0.0041),
                                         (-0.0029, 0, 0.0017, 0.0041)):
                        box((w, h, 0.0002), (cx + dx, cy + dy, z + lift), sign, bevel=0)
                frame(0.0018, 0.0018, 0.0)
                box((0.0090, 0.0090, 0.0002), (-0.0018, -0.0018, z + 0.0002),
                    plastic('patch', lerp(linear(TONES['dark'][0]), linear(TONES['orange'][0]), glow), grain=0), bevel=0)
                frame(-0.0018, -0.0018, 0.0004)
            else:
                text(kind, 0, 0, z, 0.0128, sign)
        button(SMALL_CAP, p, glow, 'dark', draw, reach=0.009)
    return build


LARGE, LESS = (0.0914, 0.0457), (0.0777, 0.0389)



def wide(name, size, letter):
    half_w, half_h = size[0] / 2, size[1] / 2
    which = 'wide-large-base' if size == LARGE else 'wide-small-base'
    return dict(name=name, size=size, base=(which, lambda: wide_base(half_w, half_h)),
                caps=[(name, wide_cap(name.upper(), half_w, half_h, letter), (0, 0), size)])


def small(name, kind):
    return dict(name=name, size=(SMALL, SMALL), base=('small-base', small_base), caps=[(name, small_cap(kind), (0, 0), (SMALL, SMALL))])


UNIT = 0.0571
KC_GAP = 0.0026
KC_SAG = 0.0013
KC_FOOT_R = 0.0028
KC_TOP_R = 0.0052
KC_FACE = 0.0148
KC_EDGE = 0.0013
KC_HEIGHT = 0.0125
KC_SUNK = 0.0012         # a cap that springs back can show a gap at the plate
KC_DISH = 0.0030
KC_FLARE = 0.45
KC_TRAVEL = 0.0050
KEY_PLASTIC = {'pearl': '#CEC8B6', 'slate': '#2D2C2A', 'held': '#E9982F'}


def keycap_paint(tone, glow):
    material = bpy.data.materials.new(f'keycap {tone}')
    material.use_nodes = True
    nodes, links = material.node_tree.nodes, material.node_tree.links
    bsdf = nodes['Principled BSDF']
    colour = lerp(linear(KEY_PLASTIC[tone]), linear(KEY_PLASTIC['held']), glow)

    def attribute(name):
        n = nodes.new('ShaderNodeAttribute')
        n.attribute_name = name
        return n.outputs[2]

    def ramp(value, low, high, to_low, to_high):
        n = nodes.new('ShaderNodeMapRange')
        n.interpolation_type = 'SMOOTHSTEP'
        links.new(value, n.inputs[0])
        for i, v in enumerate((low, high, to_low, to_high)):
            n.inputs[i + 1].default_value = v
        return n.outputs[0]

    shade = nodes.new('ShaderNodeMix')
    shade.data_type = 'RGBA'
    links.new(ramp(attribute('rise'), 0.0, 0.75, 0.0, 1.0), shade.inputs[0])
    shade.inputs[6].default_value = (*(c * KC_GRIME for c in colour), 1)
    shade.inputs[7].default_value = (*colour, 1)
    links.new(shade.outputs[2], bsdf.inputs['Base Color'])
    links.new(ramp(attribute('wear'), 0.0, 1.0, KC_ROUGH, KC_ROUGH - KC_POLISH), bsdf.inputs['Roughness'])
    bsdf.inputs['Specular IOR Level'].default_value = 0.5
    if glow > 0:
        bsdf.inputs['Emission Color'].default_value = (*linear(KEY_PLASTIC['held']), 1)
        bsdf.inputs['Emission Strength'].default_value = KC_LIT * glow
    grain = nodes.new('ShaderNodeTexNoise')
    links.new(nodes.new('ShaderNodeTexCoord').outputs['Object'], grain.inputs['Vector'])
    grain.inputs['Scale'].default_value = 1500
    grain.inputs['Detail'].default_value = 2
    bump = nodes.new('ShaderNodeBump')
    bump.inputs['Strength'].default_value = KC_GRAIN
    bump.inputs['Distance'].default_value = 0.00004
    links.new(grain.outputs[0], bump.inputs['Height'])
    links.new(bump.outputs[0], bsdf.inputs['Normal'])
    return material


KC_GRIME = 0.74
KC_ROUGH = 0.50
KC_POLISH = 0.18
KC_GRAIN = 0.80
KC_LIT = 0.22


def _round_rect(half_w, half_h, r, cy, nx, ny, corner):
    r = max(min(r, half_w, half_h), 0.00002)
    x, y = half_w - r, half_h - r

    def arc(ax, ay, start):
        return [(ax + r * math.cos(start + k / corner * math.pi / 2), ay + r * math.sin(start + k / corner * math.pi / 2))
                for k in range(corner + 1)]

    def side(a, b, n):
        return [(a[0] + (b[0] - a[0]) * k / (n + 1), a[1] + (b[1] - a[1]) * k / (n + 1)) for k in range(1, n + 1)]

    tr, tl, bl, br = arc(x, cy + y, 0), arc(-x, cy + y, math.pi / 2), arc(-x, cy - y, math.pi), arc(x, cy - y, math.pi * 1.5)
    return side(br[-1], tr[0], ny) + tr + side(tr[-1], tl[0], nx) + tl + side(tl[-1], bl[0], ny) + bl + side(bl[-1], br[0], nx) + br


def _keycap_mesh(rings, middle, height, span, material, closed=True):
    """With one eye in the middle, a space bar's top would overhang its foot."""
    mesh = bpy.data.meshes.new('keycap')
    bm = bmesh.new()
    worn, risen = bm.verts.layers.float.new('wear'), bm.verts.layers.float.new('rise')

    def vertex(x, y, z, wear, rise):
        s = (LENS - TOP) / (LENS - (height + z))
        eye = min(max(x, -span), span)
        v = bm.verts.new((eye + (x - eye) * s, y * s, height + z))
        v[worn], v[risen] = wear, rise
        return v

    made = [[vertex(x, y, z, wear, rise) for (x, y), z in zip(points, heights)] for points, heights, wear, rise in rings]
    count = len(made[0])
    for lower, upper in zip(made, made[1:]):
        for i in range(count):
            bm.faces.new((lower[i], lower[(i + 1) % count], upper[(i + 1) % count], upper[i]))
    spine = [vertex(min(max(x, -span), span), 0, middle, rings[-1][2], 1.0) for x, y in rings[-1][0]] if closed else []
    for i in range(count if closed else 0):
        j = (i + 1) % count
        if (spine[i].co - spine[j].co).length > 1e-9:
            bm.faces.new((made[-1][i], made[-1][j], spine[j], spine[i]))
        else:
            bm.faces.new((made[-1][i], made[-1][j], spine[i]))
    bmesh.ops.remove_doubles(bm, verts=spine, dist=1e-9)
    bmesh.ops.recalc_face_normals(bm, faces=bm.faces[:])
    bm.to_mesh(mesh)
    bm.free()
    return factory._place(bpy.data.objects.new('keycap', mesh), material, (0, 0, 0), sharp=35)


def keycap_body(units, tone, glow, height, scale=1.0, scoop=KC_DISH):
    unit, gap, sag, foot_r, top_r, face, edge, deep = (v * scale for v in (UNIT, KC_GAP, KC_SAG, KC_FOOT_R, KC_TOP_R, KC_FACE, KC_EDGE,
                                                                          KC_HEIGHT + KC_SUNK))
    span = (units - 1) * unit / 2
    nx, ny, corner = 20 + int(28 * (units - 1)), 20, 12
    foot = (units * unit / 2 - gap, unit / 2 - gap, foot_r, -sag)
    shoulder = (span + face + edge, face + edge, top_r, 0.0)

    def dish(x, y):
        fx, fy = min(max(abs(x) - span, 0.0) / face, 1.0), min(abs(y) / face, 1.0)
        return scoop * (fx * fx + fy * fy)

    def ring(half_w, half_h, r, cy):
        return _round_rect(half_w, half_h, r, cy, nx, ny, corner)

    rim = [dish(x, y) for x, y in ring(span + face, face, top_r - edge, 0.0)]
    rings = []
    for t in (0.0, 0.08, 0.18, 0.3, 0.42, 0.55, 0.68, 0.8, 0.9, 1.0):
        g = t + (1 - (1 - t) ** 2 - t) * KC_FLARE
        rings.append((ring(*(a + (b - a) * g for a, b in zip(foot, shoulder))),
                      [-deep + (scoop - edge + deep) * t + (z - scoop) * t ** 3 for z in rim], 0.0, t))
    for k in range(1, 7):
        a = k / 6 * math.pi / 2
        inset = edge * (1 - math.cos(a))
        rings.append((ring(shoulder[0] - inset, shoulder[1] - inset, top_r - inset, 0.0),
                      [z - edge + edge * math.sin(a) for z in rim], 1.0 if k < 6 else 0.6, 1.0))
    for f in (0.05, 0.12, 0.21, 0.32, 0.44, 0.56, 0.68, 0.8, 0.9, 0.96):
        points = ring(span + face * (1 - f), face * (1 - f), (top_r - edge) * (1 - f), 0.0)
        polish = min(max((f - 0.25) / 0.6, 0.0), 1.0)
        rings.append((points, [dish(x, y) for x, y in points], 0.55 * polish * polish * (3 - 2 * polish), 1.0))
    return _keycap_mesh(rings, 0.0, height, span, keycap_paint(tone, glow))


def keycap(units, tone='pearl'):
    def build(p, glow):
        keycap_body(units, tone, glow, TOP + KC_HEIGHT - KC_TRAVEL * p)
    return build


KEY_WIDTHS = (1, 1.25, 1.5, 1.75, 2, 2.25, 2.75, 6.25)
KEY_TONES = ('pearl', 'slate')


def keycap_scene(units, tone):
    size = (units * UNIT, UNIT)
    name = f'kc-{tone}-{units:g}'
    return dict(name=name, set='keycaps', size=size, base=(f'kc-{units:g}-plate', lambda: None), private=True, flat=TOP,
                caps=[(name, keycap(units, tone), (0, 0), size)])


KC_GLASS = 0.0022
KC_GLASS_TONES = ('#34322F', '#100F0E')
KC_GLASS_ALPHA = (0.38, 0.54)
KC_GLASS_DENSE = (0.65, 0.74)
KC_KNOB = (0.0240, 0.0188, 0.0090, 0.0034)


def keycap_glass(dense=False):
    material = bpy.data.materials.new('keys glass')
    material.use_nodes = True
    nodes, links = material.node_tree.nodes, material.node_tree.links
    bsdf = nodes['Principled BSDF']
    split = nodes.new('ShaderNodeSeparateXYZ')
    links.new(nodes.new('ShaderNodeTexCoord').outputs['Object'], split.inputs[0])
    down = nodes.new('ShaderNodeMapRange')
    links.new(split.outputs['Y'], down.inputs[0])
    for i, v in enumerate((0.06, -0.06, 0.0, 1.0)):
        down.inputs[i + 1].default_value = v
    shade = nodes.new('ShaderNodeMix')
    shade.data_type = 'RGBA'
    links.new(down.outputs[0], shade.inputs[0])
    shade.inputs[6].default_value = (*linear(KC_GLASS_TONES[0]), 1)
    shade.inputs[7].default_value = (*linear(KC_GLASS_TONES[1]), 1)
    links.new(shade.outputs[2], bsdf.inputs['Base Color'])
    clear_ = nodes.new('ShaderNodeMapRange')
    links.new(down.outputs[0], clear_.inputs[0])
    for i, v in enumerate((0.0, 1.0, *(KC_GLASS_DENSE if dense else KC_GLASS_ALPHA))):
        clear_.inputs[i + 1].default_value = v
    links.new(clear_.outputs[0], bsdf.inputs['Alpha'])
    bsdf.inputs['Roughness'].default_value = 0.28
    bsdf.inputs['Specular IOR Level'].default_value = 0.8
    return material


def glass_sheet(outline_, count=512, dense=False):
    edge = 0.0016
    return sweep([(outline_, 0, 0), (outline_, 0, KC_GLASS - edge)] + rounded(outline_, KC_GLASS, edge), (0, 0, 0), keycap_glass(dense), count,
                 bottom=False)


def key_stick_base():
    glass_sheet(round_(0.0580))


def key_stick_knob(p, glow):
    foot, top, tall, scoop = KC_KNOB
    turns = [i / 256 * math.tau for i in range(256)]

    def ring(radius):
        return [(math.cos(a) * radius, math.sin(a) * radius) for a in turns]

    rings = []
    for t in (0.0, 0.1, 0.22, 0.36, 0.5, 0.64, 0.78, 0.9, 1.0):
        g = t + (1 - (1 - t) ** 2 - t) * KC_FLARE
        rings.append((ring(foot + (top + KC_EDGE - foot) * g), [-tall + (scoop - KC_EDGE + tall) * t] * 256, 0.0, t))
    for k in range(1, 7):
        a = k / 6 * math.pi / 2
        rings.append((ring(top + KC_EDGE * math.cos(a)), [scoop - KC_EDGE + KC_EDGE * math.sin(a)] * 256, 1.0 if k < 6 else 0.6, 1.0))
    for f in (0.05, 0.12, 0.21, 0.32, 0.44, 0.56, 0.68, 0.8, 0.9, 0.96):
        polish = min(max((f - 0.25) / 0.6, 0.0), 1.0)
        rings.append((ring(top * (1 - f)), [scoop * (1 - f) ** 2] * 256, 0.55 * polish * polish * (3 - 2 * polish), 1.0))
    _keycap_mesh(rings, 0.0, 0.0125 - 0.0045 * p, 0.0, keycap_paint('pearl', glow))


def key_trackpad():
    glass_sheet(outline(rbox(0, 0, PAD[0] / 2 - 0.0010, PAD[1] / 2 - 0.0010, 0.0060)), count=2048)
    mark = bpy.data.materials.new('keys mark')
    mark.use_nodes = True
    mark.node_tree.nodes['Principled BSDF'].inputs['Base Color'].default_value = (*linear('#EDEBE6'), 1)
    mark.node_tree.nodes['Principled BSDF'].inputs['Alpha'].default_value = 0.55
    for bw, bh in ((0.0150, 0.0011), (0.0011, 0.0150)):
        box((bw, bh, 0.0001), (0, 0, KC_GLASS + 0.0001), mark, bevel=0)


TOOLBAR_GLASS = True
TOOL_SCALE = 0.62


def key_toolbar_panel(keys):
    glass_sheet(outline(rbox(0, 0, keys * CELL / 2 + END, CELL / 2, 0.0040), reach=0.5), count=2048, dense=True)


def key_tool_cap(kind):
    def build(p, glow):
        height = KC_GLASS + (KC_HEIGHT - KC_TRAVEL * p) * TOOL_SCALE
        keycap_body(1, 'slate', glow, height, TOOL_SCALE, scoop=0.0003)
        sign = plastic('sign', lerp(linear('#EDEBE6'), linear('#2A2926'), glow), rough=0.38, grain=0)
        with pose(0, 0, height):
            tool_sign(kind, 0.0003, sign, None)
    return build


CELL = 122 / PPM          # the pieces only join on whole pixels
END = 5 / PPM
TOOL_KEY = outline(rbox(0, 0, CELL / 2 - 0.0080, CELL / 2 - 0.0080, 0.0022))
TOOLS = ('adjust', 'keyboard', 'hide', 'show', 'add', 'remove', 'smaller', 'bigger', 'opacity', 'reset', 'done', 'touch')


def toolbar_panel(keys):
    half_w, half_h, edge = keys * CELL / 2 + END, CELL / 2, 0.0013
    outer = outline(rbox(0, 0, half_w, half_h, 0.0016), reach=0.5)
    sweep(rim(outer, 2048), (0, 0, 0), PANEL_EVEN, 2048, bottom=False, top=False)
    cell = outline(rbox(0, 0, CELL / 2, half_h - edge, 0.0))
    for i in range(keys):
        with inside(group('cell', location=((i - (keys - 1) / 2) * CELL, 0, 0))):
            socket(hole_of(TOOL_KEY), [(cell, 0, TOP)], 1024, PANEL_EVEN, INSET_EVEN)
    for side in (-1, 1):
        x0, x1, y = side * keys * CELL / 2, side * (half_w - edge), half_h - edge
        shape([(x0, -y), (x1, -y), (x1, y), (x0, y)], (0, 0, TOP), PANEL_EVEN, normal=(0, 0, 1))


def stroke(points, width, z, material, closed=False):
    points = list(points)
    # Overlapping tops in one plane speckle in the render.
    for i, ((x0, y0), (x1, y1)) in enumerate(zip(points, points[1:] + points[:1] if closed else points[1:])):
        length = math.hypot(x1 - x0, y1 - y0)
        box((length, width, 0.0002), ((x0 + x1) / 2, (y0 + y1) / 2, z + (i % 3) * 0.00002), material, bevel=0,
            rotation=(0, 0, math.degrees(math.atan2(y1 - y0, x1 - x0))))
    for i, (x, y) in enumerate(points):
        dot(x, y, width / 2, z + 0.00006 + (i % 2) * 0.00002, material)


def dot(x, y, radius, z, material):
    sweep([(radius, 0, z - 0.0001), (radius, 0, z + 0.0001)], (x, y, 0), material, 32)


def arc(radius, start, end, steps=24):
    return [(math.cos(math.radians(start + (end - start) * i / steps)) * radius,
             math.sin(math.radians(start + (end - start) * i / steps)) * radius) for i in range(steps + 1)]


def tool_sign(kind, z, sign, face):
    w = 0.0017
    if kind == 'adjust':
        for y, knob in ((0.0048, -0.0028), (0, 0.0032), (-0.0048, -0.0004)):
            stroke([(-0.0064, y), (0.0064, y)], 0.0011, z, sign)
            dot(knob, y, 0.0021, z + 0.0003, sign)
    elif kind == 'keyboard':
        stroke([(-0.0068, 0.0044), (0.0068, 0.0044), (0.0068, -0.0044), (-0.0068, -0.0044)], 0.0015, z, sign, closed=True)
        for x in (-0.0039, -0.0013, 0.0013, 0.0039):
            box((0.0014, 0.0014, 0.0002), (x, 0.0014, z), sign, bevel=0)
        stroke([(-0.0028, -0.0016), (0.0028, -0.0016)], 0.0013, z, sign)
    elif kind == 'show':
        lid, corner = 0.0095, 0.0095 * math.sin(math.radians(40))
        for flip in (1, -1):
            stroke([(x, flip * (y - corner)) for x, y in arc(lid, 40, 140, 16)], 0.0017, z, sign)
        stroke(arc(0.0030, 0, 360, 32)[:-1], 0.0012, z + 0.00012, sign, closed=True)
        dot(0, 0, 0.0014, z + 0.00024, sign)
    elif kind == 'hide':
        lid, corner, lift = 0.0095, 0.0095 * math.sin(math.radians(40)), 0.0012
        stroke([(x, corner + lift - y) for x, y in arc(lid, 40, 140, 16)], 0.0019, z, sign)
        for a in (60, 76, 90, 104, 120):
            t = math.radians(a)
            x, y = lid * math.cos(t), corner + lift - lid * math.sin(t)
            stroke([(x, y), (x + 0.0024 * math.cos(t), y - 0.0024 * math.sin(t))], 0.0013, z + 0.00012, sign)
    elif kind == 'add':
        stroke([(-0.0062, 0.0062), (0.0062, 0.0062), (0.0062, -0.0062), (-0.0062, -0.0062)], 0.0015, z, sign, closed=True)
        stroke([(-0.0030, 0), (0.0030, 0)], 0.0015, z, sign)
        stroke([(0, -0.0030), (0, 0.0030)], 0.0015, z + 0.00012, sign)
    elif kind == 'remove':
        stroke([(-0.0064, 0.0044), (0.0064, 0.0044)], 0.0015, z, sign)
        stroke([(-0.0018, 0.0064), (0.0018, 0.0064)], 0.0013, z, sign)
        stroke([(-0.0046, 0.0044), (-0.0038, -0.0066), (0.0038, -0.0066), (0.0046, 0.0044)], 0.0015, z, sign)
        for x in (-0.0014, 0.0014):
            stroke([(x, 0.0016), (x, -0.0038)], 0.0011, z, sign)
    elif kind in ('smaller', 'bigger'):
        stroke([(-0.0058, 0), (0.0058, 0)], 0.0022, z, sign)
        if kind == 'bigger':
            stroke([(0, -0.0058), (0, 0.0058)], 0.0022, z + 0.00012, sign)
    elif kind == 'opacity':
        stroke(arc(0.0064, 0, 360, 40)[:-1], 0.0015, z, sign, closed=True)
        shape(arc(0.0064, 90, 270, 24), (0, 0, z + 0.00025), sign, normal=(0, 0, 1))
    elif kind == 'reset':
        stroke(arc(0.0058, 50, 340, 30), w, z, sign)
        tip = arc(0.0058, 50, 50, 1)[0]
        shape([(tip[0] + 0.0040, tip[1] + 0.0012), (tip[0] - 0.0012, tip[1] + 0.0034), (tip[0] - 0.0008, tip[1] - 0.0034)],
              (0, 0, z + 0.00025), sign, normal=(0, 0, 1))
    elif kind == 'done':
        stroke([(-0.0064, -0.0004), (-0.0020, -0.0050), (0.0068, 0.0050)], 0.0022, z, sign)
    elif kind == 'touch':
        u = 0.00118                 # short pieces bead at their round joints
        tip = [(x, y + 3.0 * u) for x, y in arc(1.1 * u, 180, 0, 4)]
        palm = [(1.1, 0.1), (3.0, -0.3), (4.2, -1.3), (4.2, -3.7), (3.0, -5.5), (-0.5, -5.5), (-2.5, -3.4),
                (-3.6, -1.5), (-3.0, -0.9), (-1.1, -1.6)]
        stroke(tip + [(x * u, y * u) for x, y in palm], 0.0013, z, sign, closed=True)
        stroke([(x, y + 3.0 * u) for x, y in arc(2.7 * u, 25, 155, 6)], 0.0013, z, sign)


def tool_cap(kind):
    def build(p, glow):
        sign = plastic('sign', lerp(linear('#F4F4F4'), linear('#141314'), glow), rough=0.38, grain=0)
        face = plastic('patch', lerp(linear(TONES['dark'][0]), linear(TONES['orange'][0]), glow), grain=0)
        button(TOOL_KEY, p, glow, 'dark', lambda z: tool_sign(kind, z + 0.0002, sign, face), reach=0.009)
    return build


FPS_BOX = (990 / 2 / PPM, 270 / 2 / PPM)
FPS_RIM, FPS_DEPTH = 0.0036, 0.0026


def fps_panel():
    w, h = FPS_BOX
    slope = FPS_DEPTH * 0.45
    outer = outline(rbox(0, 0, w / 2 - LINE_W, h / 2 - LINE_W, 0.0026), reach=0.3)
    well = outline(rbox(0, 0, w / 2 - FPS_RIM - slope, h / 2 - FPS_RIM - slope, 0.0012), reach=0.3)
    z = TOP - FPS_DEPTH
    rings = rim(outer, 2048) + [(well, -slope - 0.0006, TOP, 0.25), (well, -slope - 0.0002, TOP - 0.00005, 1.0),
                                (well, -slope * 0.95, TOP - FPS_DEPTH * 0.05, 1.0), (well, -slope * 0.86, TOP - FPS_DEPTH * 0.14, 0.5), (well, 0, z)]
    sweep(rings, (0, 0, 0), PANEL, 2048, bottom=False, top=False)
    sweep([(well, -0.0002, z)], (0, 0, 0), SCREEN, 2048, bottom=False)


FPS_KEY_HEIGHT = 0.0060      # a keycap's 12.5 mm would throw a shadow three times the room it has
FPS_KEY_DRAFT = 0.0040
FPS_KEY_LIP = 0.0012
FPS_KEY_DEPTH = 0.0012
FPS_KEY_FOOT = (FPS_BOX[0] / 2 - 0.0006, FPS_BOX[1] / 2 - 0.0006)
FPS_KEY_WINDOW = (FPS_KEY_FOOT[0] - FPS_KEY_DRAFT - 0.0010 - FPS_KEY_LIP, FPS_KEY_FOOT[1] - FPS_KEY_DRAFT - 0.0010 - FPS_KEY_LIP)


def key_fps_panel():
    edge, lip, r_window = 0.0010, 0.0004, 0.0026
    span = FPS_KEY_FOOT[0] - FPS_KEY_FOOT[1]
    grow = (LENS - 0.0) / (LENS - TOP)                       # the foot, lower than a panel's face, is drawn smaller
    foot = (span + (FPS_KEY_FOOT[1]) * grow, FPS_KEY_FOOT[1] * grow, KC_FOOT_R * 0.8)
    shoulder = (FPS_KEY_FOOT[0] - FPS_KEY_DRAFT, FPS_KEY_FOOT[1] - FPS_KEY_DRAFT, 0.0040)
    win_w, win_h = FPS_KEY_WINDOW

    def ring(half_w, half_h, r):
        return _round_rect(half_w, half_h, r, 0.0, 48, 12, 12)

    count = len(ring(*foot))
    rings = []
    for t in (0.0, 0.12, 0.26, 0.42, 0.58, 0.74, 0.88, 1.0):
        g = t + (1 - (1 - t) ** 2 - t) * KC_FLARE
        rings.append((ring(*(a + (b - a) * g for a, b in zip(foot, shoulder))), [-FPS_KEY_HEIGHT + (FPS_KEY_HEIGHT - edge) * t] * count, 0.0, t))
    for k in range(1, 7):
        a = k / 6 * math.pi / 2
        inset = edge * (1 - math.cos(a))
        rings.append((ring(shoulder[0] - inset, shoulder[1] - inset, shoulder[2] - inset), [-edge + edge * math.sin(a)] * count,
                      1.0 if k < 6 else 0.6, 1.0))
    rings.append((ring(win_w + lip + 0.0002, win_h + lip + 0.0002, r_window + lip), [0.0] * count, 0.3, 1.0))
    for k in range(0, 5):
        a = k / 4 * math.pi / 2
        out = lip * (1 - math.sin(a))
        rings.append((ring(win_w + out, win_h + out, r_window + out), [-lip * (1 - math.cos(a))] * count, 1.0, 1.0))
    rings.append((ring(win_w - 0.0002, win_h - 0.0002, r_window - 0.0002), [-FPS_KEY_DEPTH] * count, 0.0, 1.0))
    _keycap_mesh(rings, 0.0, FPS_KEY_HEIGHT, span, keycap_paint('slate', 0.0), closed=False)
    _keycap_mesh([(ring(win_w + 0.0001, win_h + 0.0001, r_window), [-FPS_KEY_DEPTH] * count, 0.0, 1.0)], -FPS_KEY_DEPTH, FPS_KEY_HEIGHT,
                 span, SCREEN)


def key_fps_screen():
    s = (LENS - TOP) / (LENS - (FPS_KEY_HEIGHT - FPS_KEY_DEPTH))
    span = FPS_KEY_FOOT[0] - FPS_KEY_FOOT[1]
    return span + (FPS_KEY_WINDOW[0] - 0.0002 - span) * s, (FPS_KEY_WINDOW[1] - 0.0002) * s


# The app slides the knob over its base.
SCENES = [
    dict(name='stick', size=(0.128, 0.128), base=('stick-base', stick_base), flat=WELL,
         caps=[('stick-knob', stick_knob, (0, 0), (0.128, 0.128), (0, 0, 0.0524, 0.0524))]),
    dict(name='stick-r', size=(0.128, 0.128), base=('stick-base', stick_base), flat=WELL,
         caps=[('stick-knob-r', lambda p, glow: stick_knob(p, glow, 'R'), (0, 0), (0.128, 0.128), (0, 0, 0.0524, 0.0524))]),
    dict(name='stick-k', size=(0.128, 0.128), base=('stick-base-k', key_stick_base), flat=KC_GLASS,
         caps=[('stick-knob-k', key_stick_knob, (0, 0), (0.128, 0.128), (0, 0, 0.0524, 0.0524))]),
    dict(name='trackpad', size=PAD, base=('trackpad', trackpad), caps=[]),
    dict(name='trackpad-k', size=PAD, base=('trackpad-k', key_trackpad), caps=[]),
] + [dict(name=n, size=(FACE, FACE), base=('face-base', face_base), caps=[(n, face_cap(n), (0, 0), (FACE, FACE))]) for n in 'abxy'] + [
    dict(name='dpad', size=(DPAD, DPAD), base=('dpad-base', dpad_base),
         caps=[(f'dpad-{way}', dpad_cross(way), (0, 0), (DPAD, DPAD)) for way in WAYS]),
    wide('lb', LARGE, 0.0235), wide('rt', LARGE, 0.0235), wide('lt', LESS, 0.0190), wide('rb', LESS, 0.0190),
    small('view', 'view'), small('menu', 'menu'), small('l3', 'L3'), small('r3', 'R3'),
] + [keycap_scene(units, tone) for tone in KEY_TONES for units in KEY_WIDTHS] + [
    dict(name=f'tool-{kind}', set='tools', size=(CELL, CELL), private=True,
         base=('toolbar', lambda: (key_toolbar_panel if TOOLBAR_GLASS else toolbar_panel)(1)), flat=KC_GLASS if TOOLBAR_GLASS else None,
         caps=[(f'tool-{kind}', (key_tool_cap if TOOLBAR_GLASS else tool_cap)(kind), (0, 0), (CELL, CELL))]) for kind in TOOLS
]

PRESS = [(0.0, 0.0), (0.10, 0.0), (0.32, 0.0), (0.60, 0.0), (0.86, 0.0), (1.0, 0.45), (1.0, 1.0)]
RELEASE = [(0.52, 0.2), (0.08, 0.0), (-0.13, 0.0), (-0.04, 0.0)]
POSES = PRESS + RELEASE
if QUICK:
    POSES = [PRESS[0], PRESS[3], PRESS[6], RELEASE[2]]


def shoot(path, cx, cy, width, height, ppm=PPM):
    camera_data.ortho_scale = max(width, height)
    scene.render.resolution_x = round(width * ppm)
    scene.render.resolution_y = round(height * ppm)
    camera.location = (cx, cy, 3)
    scene.render.filepath = path
    bpy.ops.render.render(write_still=True)


def read(path):
    import numpy
    image = bpy.data.images.load(path, check_existing=False)
    w, h = image.size
    pixels = numpy.empty(w * h * 4, dtype=numpy.float32)
    image.pixels.foreach_get(pixels)
    bpy.data.images.remove(image)
    os.remove(path)
    pixels = pixels.reshape(h, w, 4)
    # The catcher leaves a percent or two of noise where there is nothing.
    pixels[..., 3] *= numpy.clip((pixels[..., 3] - 0.012) / 0.04, 0.0, 1.0)
    return pixels


def save(name, pixels):
    h, w = pixels.shape[:2]
    out = bpy.data.images.new(name, w, h, alpha=True)
    out.pixels.foreach_set(pixels.ravel())
    out.filepath_raw = os.path.join(OUT, f'{name}.png')
    out.file_format = 'PNG'
    out.save()
    bpy.data.images.remove(out)


def bounds(frames):
    """Blender's rows run bottom up."""
    import numpy
    mask = None
    for pixels in frames:
        alpha = pixels[..., 3] > 0.008
        mask = alpha if mask is None else (mask | alpha)
    rows, cols = numpy.where(mask)
    h, w = mask.shape
    return max(cols.min() - 2, 0), min(cols.max() + 3, w), max(rows.min() - 2, 0), min(rows.max() + 3, h)


def run(spec, done, places):
    import numpy
    width, height = spec['size']
    full_w, full_h = width + MARGIN_NEAR + MARGIN_FAR, height + MARGIN_NEAR + MARGIN_FAR
    shift = (MARGIN_FAR - MARGIN_NEAR) / 2
    rows = round(full_h * PPM)
    centre = ((MARGIN_NEAR + width / 2) * PPM, (MARGIN_NEAR + height / 2) * PPM)
    scratch = os.path.join(OUT, '.frame.png')
    base_name, build_base = spec['base']
    seed = zlib.crc32(base_name.encode())
    factory.rng.seed(seed)
    RND.seed(seed)
    base = group(base_name)
    with inside(base):
        build_base()
    if base_name not in done and not spec.get('private'):
        done.add(base_name)
        shoot(scratch, shift, -shift, full_w, full_h)
        pixels = read(scratch)
        far = round(0.022 * PPM)
        pixels[:max(rows - round(centre[1] * 2 - MARGIN_NEAR * PPM) - far, 0)] = 0
        pixels[:, round(centre[0] * 2 - MARGIN_NEAR * PPM) + far:] = 0
        left, right, bottom, top = bounds([pixels])
        save(base_name, numpy.ascontiguousarray(pixels[bottom:top, left:right]))
        places[base_name] = {'file': f'{base_name}.png', 'w': int(right - left), 'h': int(top - bottom),
                             'cx': round(centre[0] - left, 1), 'cy': round(centre[1] - (rows - top), 1),
                             'controlW': round(width * PPM), 'controlH': round(height * PPM)}
    flat = spec.get('flat')
    for o in members(base):
        if flat is None:
            o.is_shadow_catcher = True
        else:
            o.hide_render = True
    ground.location.z = flat or 0.0
    for cap_name, build, (x, y), (cap_w, cap_h), *rest in spec['caps']:
        frames = []
        bx, by, bw, bh = rest[0] if rest else (x, y, cap_w, cap_h)
        x0, x1 = round(centre[0] + (bx - bw / 2 - 0.009) * PPM), round(centre[0] + (bx + bw / 2 + 0.021) * PPM)
        y0, y1 = round(centre[1] - (by + bh / 2 + 0.009) * PPM), round(centre[1] - (by - bh / 2 - 0.021) * PPM)
        for p, glow in POSES:
            holder = group(cap_name)
            factory.rng.seed(seed)
            with inside(holder):
                build(p, glow)
            shoot(scratch, shift, -shift, full_w, full_h)
            pixels = read(scratch)
            # Far from the cap the catcher leaves only a trace of noise.
            near = numpy.zeros(pixels.shape[:2], dtype=bool)
            near[max(rows - y1, 0):rows - y0, max(x0, 0):x1] = True
            pixels[~near] = 0
            frames.append(pixels)
            clear(holder)
        left, right, bottom, top = bounds(frames)
        save(cap_name, numpy.ascontiguousarray(numpy.concatenate([f[bottom:top, left:right] for f in frames], axis=1)))
        mine = (centre[0] + x * PPM, centre[1] - y * PPM)
        down = len(PRESS) if not QUICK else 3
        places[cap_name] = {'file': f'{cap_name}.png', 'frameW': int(right - left), 'frameH': int(top - bottom), 'frames': len(POSES),
                            'fps': FPS, 'cx': round(mine[0] - left, 1), 'cy': round(mine[1] - (rows - top), 1),
                            'controlW': round(cap_w * PPM), 'controlH': round(cap_h * PPM),
                            'press': list(range(down)), 'release': list(range(down, len(POSES))) + [0], 'held': down - 1,
                            'base': base_name, 'offsetX': round(x * PPM, 1), 'offsetY': round(-y * PPM, 1)}
    ground.location.z = 0.0
    clear(base)


def run_toolbar(places):
    import numpy
    seed = zlib.crc32(b'toolbar')
    factory.rng.seed(seed)
    RND.seed(seed)
    base = group('toolbar')
    with inside(base):
        (key_toolbar_panel if TOOLBAR_GLASS else toolbar_panel)(3)
    near, far, cut, cell, end = 26, 84, 24, 122, 5
    width, height = near + end + 3 * cell + end + far, near + cell + far
    camera_data.ortho_scale = max(width, height) / PPM
    scene.render.resolution_x, scene.render.resolution_y = width, height
    camera.location = ((width / 2 - near - end - 1.5 * cell) / PPM, (cell / 2 + near - height / 2) / PPM, 3)
    scratch = os.path.join(OUT, '.frame.png')
    scene.render.filepath = scratch
    bpy.ops.render.render(write_still=True)
    pixels = read(scratch)
    pixels[height - (near - 3):] = 0      # the panel's shadow falls down and right
    pixels[:, :near - 3] = 0
    left, right, bottom, top = bounds([pixels])
    left, top = near - 3, height - (near - 3)
    a = near + end + cut
    for name, x0, x1 in (('toolbar-left', left, a), ('toolbar-middle', a + cell, a + 2 * cell), ('toolbar-right', a + 2 * cell, right)):
        save(name, numpy.ascontiguousarray(pixels[bottom:top, x0:x1]))
        places[name] = {'file': f'{name}.png', 'w': int(x1 - x0), 'h': int(top - bottom)}
    clear(base)
    return {'left': 'toolbar-left', 'middle': 'toolbar-middle', 'right': 'toolbar-right',
            'join': 'left, then (keys - 1) middles, then right, side by side with their tops level',
            'keySize': cell, 'keyPitch': cell,
            'firstKeyX': near + end + cell / 2 - int(left), 'keyY': near + cell / 2 - int(height - top),
            'panelLeft': near - int(left), 'panelTop': near - int(height - top), 'panelEnd': end}


def run_fps(places, name='fps-panel', glass_name='fps-glass', build=None, screen=None, shade_by=1.0):
    import numpy
    seed = zlib.crc32(b'fps')
    factory.rng.seed(seed)
    RND.seed(seed)
    base = group('fps')
    with inside(base):
        (build or fps_panel)()
    ppm = PPM * 2
    w, h = FPS_BOX
    full_w, full_h = w + MARGIN_NEAR + MARGIN_FAR, h + MARGIN_NEAR + MARGIN_FAR
    shift = (MARGIN_FAR - MARGIN_NEAR) / 2
    scratch = os.path.join(OUT, '.frame.png')
    shoot(scratch, shift, -shift, full_w, full_h, ppm)
    pixels = read(scratch)
    rows = pixels.shape[0]
    centre = ((MARGIN_NEAR + w / 2) * ppm, (MARGIN_NEAR + h / 2) * ppm)
    far = round(0.016 * ppm)
    pixels[:max(rows - round(centre[1] * 2 - MARGIN_NEAR * ppm) - far, 0)] = 0
    pixels[:, round(centre[0] * 2 - MARGIN_NEAR * ppm) + far:] = 0
    edge = round(MARGIN_NEAR * ppm) - 4
    pixels[rows - edge:] = 0
    pixels[:, :edge] = 0
    left, right, bottom, top = bounds([pixels])
    left, top = edge, rows - edge
    part = numpy.ascontiguousarray(pixels[bottom:top, left:right])
    save(name, part)
    cx, cy = centre[0] - left, centre[1] - (rows - top)
    slope = FPS_DEPTH * 0.45
    half = ((w / 2 - FPS_RIM - slope) * ppm, (h / 2 - FPS_RIM - slope) * ppm)
    if screen:
        half = (screen[0] * ppm, screen[1] * ppm)
    display = [round(cx - half[0]) + 1, round(cy - half[1]) + 1, round(half[0] * 2) - 2, round(half[1] * 2) - 2]
    dx, dy, dw, dh = display
    pad = round(dh * 0.11)
    column = round(dw * 0.27)
    places[name] = {
        'file': f'{name}.png', 'w': int(right - left), 'h': int(top - bottom), 'cx': round(cx, 1), 'cy': round(cy, 1),
        'controlW': round(w * ppm), 'controlH': round(h * ppm), 'scale': 2,
        'display': {'x': dx, 'y': dy, 'w': dw, 'h': dh},
        'text': {'numberRight': dx + pad + column, 'numberBaseline': dy + round(dh * 0.60), 'unitBaseline': dy + dh - pad,
                 'numberSize': round(dh * 0.50), 'unitSize': round(dh * 0.28)},
        'graph': {'x': dx + pad * 2 + column, 'y': dy + pad, 'w': dw - pad * 3 - column, 'h': dh - pad * 2},
    }
    hh, ww = part.shape[:2]
    ys, xs = numpy.mgrid[0:hh, 0:ww].astype(numpy.float32)
    ys = hh - 1 - ys
    u, v = (xs - dx) / dw, (ys - dy) / dh
    inside_ = (u >= 0) & (u <= 1) & (v >= 0) & (v <= 1)
    shade = (0.34 * numpy.exp(-(ys - dy) / (dh * 0.10)) + 0.10 * numpy.exp(-(xs - dx) / (dh * 0.06))) * shade_by
    sheen = 0.075 * numpy.exp(-(((u - 0.20) * dw + (v - 0.5) * dh * 0.55) / (dw * 0.075)) ** 2) + 0.035 * numpy.clip(1 - v * 1.6, 0, 1)
    shade, sheen = numpy.where(inside_, shade, 0), numpy.where(inside_, sheen, 0)
    alpha = sheen + shade * (1 - sheen)
    glass = numpy.zeros((hh, ww, 4), dtype=numpy.float32)
    glass[..., :3] = (sheen / numpy.maximum(alpha, 1e-6))[..., None]
    glass[..., 3] = alpha
    save(glass_name, glass)
    places[glass_name] = {'file': f'{glass_name}.png', 'w': int(ww), 'h': int(hh), 'over': name}
    clear(base)


def wanted(name):
    return not ONLY or name in ONLY


chosen = [s for s in SCENES if wanted(s['name']) or (ONLY and s.get('set') in ONLY)]
info = os.path.join(OUT, 'sprites.json')
sheet = json.load(open(info)) if os.path.exists(info) else {'sprites': {}}
sheet.update({'pixelsPerMetre': PPM, 'screen': [3168, 1440]})
places = sheet['sprites']
done = set()
for spec in chosen:
    run(spec, done, places)
    json.dump(sheet, open(info, 'w'), indent=1)
    print('RENDERED', spec['name'], flush=True)
if wanted('toolbar') or wanted('tools'):
    sheet['toolbar'] = run_toolbar(places)
    json.dump(sheet, open(info, 'w'), indent=1)
    print('RENDERED toolbar', flush=True)
if wanted('fps'):
    run_fps(places)
    json.dump(sheet, open(info, 'w'), indent=1)
    print('RENDERED fps', flush=True)
if wanted('fps') or wanted('fps-k'):
    run_fps(places, 'fps-panel-k', 'fps-glass-k', key_fps_panel, key_fps_screen(), shade_by=0.5)
    json.dump(sheet, open(info, 'w'), indent=1)
    print('RENDERED fps-k', flush=True)
