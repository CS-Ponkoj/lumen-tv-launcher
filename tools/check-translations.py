#!/usr/bin/env python3
"""Checks every res/values-xx/strings.xml against the English res/values/strings.xml.

For each language: every translatable string, plural and array is present, nothing is left over,
each translation uses the same placeholders (%1$s, %d, %%...) as the English, and arrays have the
same number of items.
"""
import pathlib
import re
import sys
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parent.parent
RES = ROOT / 'res'
PLACEHOLDER = re.compile(r'%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[sdfx%]')


def load(path):
    entries = {}
    for el in ET.parse(path).getroot():
        name = el.get('name')
        if el.get('translatable') == 'false':
            continue
        if el.tag == 'string':
            entries[('string', name)] = [el.text or '']
        elif el.tag == 'plurals':
            entries[('plurals', name)] = [i.text or '' for i in el.findall('item')]
        elif el.tag == 'string-array':
            entries[('array', name)] = [i.text or '' for i in el.findall('item')]
    return entries


def placeholders(texts):
    return sorted({p for t in texts for p in PLACEHOLDER.findall(t)})


def main() -> int:
    base = load(RES / 'values' / 'strings.xml')
    problems = []
    langs = sorted(p for p in RES.glob('values-*') if (p / 'strings.xml').exists())
    for folder in langs:
        lang = folder.name[len('values-'):]
        tr = load(folder / 'strings.xml')
        for key, texts in base.items():
            kind, name = key
            if key not in tr:
                problems.append(f'{lang}: missing {kind} "{name}"')
                continue
            if placeholders(texts) != placeholders(tr[key]):
                problems.append(f'{lang}: {kind} "{name}" uses {placeholders(tr[key])}, English uses {placeholders(texts)}')
            if kind == 'array' and len(texts) != len(tr[key]):
                problems.append(f'{lang}: array "{name}" has {len(tr[key])} items, English has {len(texts)}')
            if any(not t.strip() for t in tr[key]):
                problems.append(f'{lang}: {kind} "{name}" is empty')
        for key in tr:
            if key not in base:
                problems.append(f'{lang}: "{key[1]}" is not in the English file')
    listed = [i.text for i in ET.parse(RES / 'values' / 'languages.xml').getroot()
              .find("string-array[@name='translations']").findall('item')]
    folders = {'en'} | {p.name[len('values-'):].replace('-r', '-') for p in langs}
    for tag in sorted(folders - set(listed)):
        problems.append(f'{tag}: has strings but is missing from res/values/languages.xml')
    for tag in sorted(set(listed) - folders):
        problems.append(f'{tag}: listed in res/values/languages.xml but res/values-{tag}/strings.xml does not exist')
    if problems:
        print('Translation problems:', file=sys.stderr)
        for p in problems:
            print('  ' + p, file=sys.stderr)
        return 1
    print(f'Translations OK: {len(base)} entries in {", ".join(p.name[7:] for p in langs) or "no other language"}')
    return 0


if __name__ == '__main__':
    sys.exit(main())
