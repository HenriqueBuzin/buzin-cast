#!/usr/bin/env python3
"""Export the Fire OS translations used by the Vega interface."""
import argparse
import json
from pathlib import Path
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
VEGA_LOCALES = ROOT / 'vega/src/i18n'
FIRE_OS_RES = ROOT / 'app/src/main/res'


def android_text(value):
    if value.startswith('"') and value.endswith('"'):
        value = value[1:-1]
    value = re.sub(r"""\\([nrt'"\\])""", lambda m: {'n': '\n', 'r': '\r', 't': '\t'}.get(m[1], m[1]), value)
    next_position = 0

    def argument(match):
        nonlocal next_position
        if match[0] == '%%':
            return '%'
        if match[1]:
            return '{' + str(int(match[1]) - 1) + '}'
        result = '{' + str(next_position) + '}'
        next_position += 1
        return result

    return re.sub(r'%%|%(?:(\d+)\$)?[sd]', argument, value)


def translations():
    mapping = json.loads((VEGA_LOCALES / 'fireosKeys.json').read_text(encoding='utf-8'))
    catalogs = {}
    for folder in sorted(FIRE_OS_RES.glob('values*')):
        if not (folder / 'strings.xml').is_file():
            continue
        tag = 'en' if folder.name == 'values' else folder.name.removeprefix('values-').replace('-r', '-')
        wanted = set(mapping.values())
        values = {}
        for file in sorted(folder.glob('*strings.xml')):
            for entry in ET.parse(file).getroot().findall('string'):
                key = entry.get('name')
                if key not in wanted:
                    continue
                if key in values:
                    raise ValueError(f'Duplicate Fire OS string {key} in {folder.name}')
                values[key] = android_text(''.join(entry.itertext()).strip())
        catalogs[tag] = {name: values[original] for name, original in mapping.items() if original in values}
    missing = mapping.keys() - catalogs['en'].keys()
    if missing:
        raise ValueError(f'Missing Fire OS source strings: {", ".join(sorted(missing))}')
    return catalogs


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check', action='store_true', help='Fail if the checked-in catalog differs')
    args = parser.parse_args()
    path = VEGA_LOCALES / 'fireosStrings.json'
    output = json.dumps(translations(), indent=2, ensure_ascii=False) + '\n'
    if args.check:
        if path.read_text(encoding='utf-8') != output:
            sys.exit('Vega Fire OS translations differ. Run tools/prepare_vega_locale.py.')
    else:
        path.write_text(output, encoding='utf-8')


if __name__ == '__main__':
    main()
