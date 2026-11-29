#!/usr/bin/env python3
"""
The phones that play, from docs/phones.json, where each report is kept: a phone, its brand and GPU, and every report on
it (the driver, how it ran, where it came from, when), and how a brand reads where its maker sells under several
names. Writes docs/phones.md's "Reported working" by brand and by GPU,
and the README's counts. pocketfoundry.dev's phones page reads the JSON itself.

    tools/phones.py           write them
    tools/phones.py --check   exit 1 if they're behind the JSON
"""
import json
import re
import sys
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
DATA = ROOT / 'docs/phones.json'
DOC = ROOT / 'docs/phones.md'
README = ROOT / 'README.md'
SECTION = '## Reported working'
END = 'Yours works, or doesn\'t?'


def natural(text):
    """'Galaxy S9' before 'Galaxy S10'."""
    return [int(part) if part.isdigit() else part.lower() for part in re.split(r'(\d+)', text)]


def family(gpu):
    """'Mali-G77' -> 'Mali', 'Adreno 650' -> 'Adreno'."""
    return re.split(r'[- ]', gpu)[0]


def cell(report):
    """How it ran, the link to where it was reported on it."""
    text = report['result']
    return f'[{text}]({report["link"]})' if report.get('link') else text


def reported(phones, brand_names):
    lines = [SECTION, '',
             "From players' reports, the game results players share, and tests on the vivo and on remote test phones. "
             '[pocketfoundry.dev/phones](https://pocketfoundry.dev/phones/) has them with a search and filters by brand '
             'and GPU; [phones.json](phones.json) is where they\'re kept.', '',
             '### By brand', '']
    brands = defaultdict(list)
    for phone in phones:
        brands[phone['brand']].append(phone)
    for brand in sorted(brands, key=str.lower):
        lines += [f'#### {brand_names.get(brand, brand)}', '', '| Phone | GPU | Driver | FPS |', '|---|---|---|---|']
        for phone in sorted(brands[brand], key=lambda p: natural(p['phone'])):
            for i, report in enumerate(sorted(phone['reports'], key=lambda r: r['date'] or '', reverse=True)):
                first = i == 0
                lines.append(f'| {phone["phone"] if first else ""} | {phone["gpu"] if first else ""} | '
                             f'{report["driver"]} | {cell(report)} |')
        lines.append('')
    lines += ['### By GPU', '', '| GPU | Phones |', '|---|---|']
    gpus = defaultdict(list)
    for phone in phones:
        gpus[phone['gpu']].append(phone['phone'])
    for gpu in sorted(gpus, key=lambda g: (family(g).lower(), natural(g))):
        lines.append(f'| {gpu} | {", ".join(sorted(gpus[gpu], key=natural))} |')
    return '\n'.join(lines) + '\n\n'


def doc(data, text):
    start = text.index(SECTION)
    end = text.index(END, start)
    return text[:start] + reported(data['phones'], data['brands']) + text[end:]


def readme(phones, text):
    total = len(phones)
    by_family = defaultdict(list)
    for phone in phones:
        by_family[family(phone['gpu'])].append(phone)
    mali = len(by_family['Mali'])
    share = 'more than half' if mali * 2 > total else 'half' if mali * 2 == total else 'many'

    def span(family_name, prefix=''):
        numbers = sorted({int(m.group(1)) for p in by_family[family_name] if (m := re.search(r'(\d+)', p['gpu']))})
        return f'{prefix}{numbers[0]} to {prefix}{numbers[-1]}'

    text = re.sub(r'^\d+ phones play so far, and [^.]* of them have a Mali GPU\.',
                  f'{total} phones play so far, and {share} of them have a Mali GPU.', text, flags=re.M)
    text = re.sub(r'(\| Mali \| [^|]+\| )\d+ phones, G\d+ to G\d+',
                  lambda m: f'{m.group(1)}{mali} phones, {span("Mali", "G")}', text)
    text = re.sub(r'(\| Adreno 6xx and newer \| [^|]+\| )\d+ phones, \d+ to \d+',
                  lambda m: f'{m.group(1)}{len(by_family["Adreno"])} phones, {span("Adreno")}', text)
    text = re.sub(r'(\| Xclipse \| [^|]+\| )\d+ phones',
                  lambda m: f'{m.group(1)}{len(by_family["Xclipse"])} phones', text)
    return text


def main():
    data = json.loads(DATA.read_text())
    phones = data['phones']
    outputs = {DOC: doc(data, DOC.read_text()), README: readme(phones, README.read_text())}
    behind = [path for path, text in outputs.items() if path.read_text() != text]
    if '--check' in sys.argv:
        for path in behind:
            print(f'{path.relative_to(ROOT)} is behind docs/phones.json: run tools/phones.py', file=sys.stderr)
        sys.exit(1 if behind else 0)
    for path in behind:
        path.write_text(outputs[path])
    reports = sum(len(p['reports']) for p in phones)
    print(f'{len(phones)} phones, {reports} reports' + (f'; wrote {", ".join(p.name for p in behind)}' if behind else ''))


if __name__ == '__main__':
    main()
