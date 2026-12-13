#!/usr/bin/env python3
"""Fails if user-facing text is written directly in the Java code instead of res/values/strings.xml.

A string literal is flagged when it looks like words a person would read: it contains a letter and
either a space or a capital letter, and it is not one of the technical shapes below (package and
intent names, URLs, date patterns, HTML/CSS, preference keys...).

A line that really needs such a literal can end with the comment  // i18n-ignore
"""
import pathlib
import re
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
LITERAL = re.compile(r'"((?:[^"\\\n]|\\.)*)"')

TECHNICAL = [
    re.compile(r'^[a-z][\w]*(\.[\w$]+)+$'),           # com.netflix.ninja, android.intent.action.MAIN
    re.compile(r'^(https?|package|content|file):'),     # URLs and URIs
    re.compile(r'[<>{};=]'),                            # HTML, CSS, HTTP fragments
    re.compile(r'^[\s\W\d]*$'),                         # no letters: " · ", "%", "\n"
    re.compile(r'^[a-z][a-z0-9_]*$'),                   # keys: "weather_city", "night"
    re.compile(r'^[a-z]+/[a-z]+$'),                     # scene keys: "day/snow"
    re.compile(r'^[hHmsaEdMyk:,. ]+$'),                 # time/date patterns: "h:mm a", "HH:mm"
    re.compile(r'^EEEE'),                               # skeletons for getBestDateTimePattern
    re.compile(r'^sans-serif'),                         # font families
    re.compile(r'^[A-Z]{2}$'),                          # country codes
    re.compile(r'^(Etc/|UTF-8|ISO-8859-1|GET|POST)'),
    re.compile(r'^(\\r\\n)?(HTTP/1\.1|Content-|Connection)'),   # HTTP headers
    re.compile(r'^(lumen-[a-z]+|Uploaded-)$'),          # thread names, file name prefixes
]


def is_text(lit: str) -> bool:
    if not re.search(r'[A-Za-z]', lit):
        return False
    if not (' ' in lit or re.search(r'[A-Z]', lit)):
        return False
    return not any(p.search(lit) for p in TECHNICAL)


def main() -> int:
    problems = []
    for java in sorted((ROOT / 'src').rglob('*.java')):
        in_block_comment = False
        for n, line in enumerate(java.read_text(encoding='utf-8').splitlines(), 1):
            code = line
            if in_block_comment:
                if '*/' not in code:
                    continue
                code = code.split('*/', 1)[1]
                in_block_comment = False
            if code.strip().startswith(('/*', '*')):
                in_block_comment = '*/' not in code
                continue
            if 'i18n-ignore' in code:
                continue
            code = re.sub(r'//.*$', '', code) if '"' not in code.split('//')[0][-1:] else code
            for m in LITERAL.finditer(code):
                if is_text(m.group(1)):
                    problems.append(f'{java.relative_to(ROOT)}:{n}: "{m.group(1)}"')
    if problems:
        print('Text written directly in the code; move it to res/values/strings.xml:', file=sys.stderr)
        for p in problems:
            print('  ' + p, file=sys.stderr)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
