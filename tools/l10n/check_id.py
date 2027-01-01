#!/usr/bin/env python3
"""Fails when interface text has no Indonesian translation.

  check_id.py          check the app
  check_id.py test     self-test

Looks at every text handed to tr()/trf(), at every other literal that reads like a sentence or a
label, and at res/values/strings.xml. Two ways to fix a failure:
  shown to people      wrap it in tr()/trf(), add it to res/values/l10n_noov.xml and values-in/l10n_noov.xml
                       (the name is l10n.res_name(text))
  not shown, or the same in Indonesian   add it to english_ok.txt next to this file, under the heading that says why
"""
# ponytail: reads source text, so a lone word that reaches tr() through a variable is only seen after
# title/label/text =. Resolving variables would need the Kotlin compiler.
import os, re, sys, xml.etree.ElementTree as ET
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import ktlex, l10n

OK = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'english_ok.txt')
SENTENCE = re.compile(r"^[^\w%]*(?:%s )?[A-Z%][\w’'%]*[ ,.!?…]")
WRAPPED = re.compile(r'\btrf?\(\s*$')
LABEL = re.compile(r'(?:\b(?:title|label|text|caption|summary|detail|contentDescription|placeholder)(?:En)?\s*=\s*|\bText\(\s*|\btr\((?:if|when)\b[^"\n]*(?:"[^"\n]*"[^"\n]*)?)$')
DEVELOPER = re.compile(r'(?:\bLog\.\w+|\bDiagLog\.\w+|\brequire(?:NotNull)?|\bcheck(?:NotNull)?|\berror|\bRegex|\bprintln|@\w+|IllegalStateException|IllegalArgumentException|CancellationException)\([^"]*(?:"[^"]*"[^"]*)*$')


def joined(src):
    """(pattern, start) of each literal, with `"a" + "b"` read as one."""
    lits, i = ktlex.lex(src), 0
    while i < len(lits):
        start, text = lits[i].start, ''
        while True:
            text += ''.join(v if k == 't' else '%s' for k, v in lits[i].parts)
            i += 1
            if i == len(lits) or not re.fullmatch(r'\s*\+\s*', src[lits[i - 1].end:lits[i].start]): break
        yield text, start


def interface_texts(src):
    for lit in ktlex.lex(src):  # text inside a blank: "${tab.title}, ${tr("New")}"
        for kind, code in lit.parts:
            if kind == 'e' and '"' in code: yield from ((t, lit.start) for t, _ in interface_texts(code))
    for text, start in joined(src):
        before = src[max(0, start - 160):start]
        line = before.rsplit('\n', 1)[-1]
        letters = text.replace('%s', '')
        if WRAPPED.search(before):
            if letters: yield text, start
        elif DEVELOPER.search(line) or not re.search(r'[A-Za-z]{2}', letters):
            continue
        elif (SENTENCE.match(text) and re.search(r'[a-z]{2}', letters)) or (LABEL.search(before) and re.fullmatch(r'[A-Z][a-z]+…?', text)):
            yield text, start


def allowed():
    lines = open(OK, encoding='utf-8').read().split('\n')
    return {l.replace('\\n', '\n') for l in lines if l and not l.startswith('# ')}


def entries(folder, file):
    return {e.get('name'): l10n.unxml_text(e.text or '') for e in ET.parse(os.path.join(l10n.RES, folder, file)).getroot()}


def broken_resources():
    """What the build or the screen would trip over in our own two files."""
    english, ours = entries('values', 'l10n_noov.xml'), entries('values-in', 'l10n_noov.xml')
    for folder, own in (('values', english), ('values-in', ours)):
        for name in own.keys() & entries(folder, 'l10n_strings.xml').keys():
            yield f'{folder}/l10n_noov.xml: {name} is in l10n_strings.xml too; delete it here'
    default = entries('values', 'l10n_strings.xml') | english
    for name, text in ours.items():
        if name not in default: yield f'values/l10n_noov.xml: {name} is missing ({text!r})'
        elif l10n.ph_count(text) != l10n.ph_count(default[name]): yield f'values-in/l10n_noov.xml: {name} needs the blanks of {default[name]!r}'


def missing():
    names = entries('values-in', 'l10n_strings.xml').keys() | entries('values-in', 'l10n_noov.xml').keys()
    have = {re.sub(r'(?<=^l_.{12})_.*', '', k) for k in names}
    ok, used, found = allowed(), set(), []
    for f in l10n.kt_files():
        src = open(f, encoding='utf-8').read()
        for text, start in interface_texts(src):
            if text in ok: used.add(text)
            elif l10n.res_name(text) not in have:
                found.append((f'{os.path.relpath(f, l10n.ROOT)}:{src.count(chr(10), 0, start) + 1}', text))
    done = entries('values-in', 'strings.xml')
    for name, text in entries('values', 'strings.xml').items():
        if text in ok: used.add(text)
        elif name not in done: found.append((f'app/src/main/res/values/strings.xml {name}', text))
    return found, ok - used


def test():
    src = '''val a = tr("Save"); val b = trf("Hello %s", x); val c = "Tap here " + "to start."; Log.w(T, "Not for people.")
        Text("Home"); val id = "chat_id"; tr(if (on) "Pause" else "Play"); require(x) { "x" }; enum("Blue"); val d = "${tab.title}, ${tr("new cards")}"'''
    assert [t for t, _ in interface_texts(src)] == ['new cards', 'Save', 'Hello %s', 'Tap here to start.', 'Home', 'Pause', 'Play'], list(interface_texts(src))
    print('test: ok')


if __name__ == '__main__':
    if sys.argv[1:] == ['test']: test(); sys.exit()
    found, unused = missing()
    broken = sorted(broken_resources())
    print(*broken, sep='\n', end='\n' if broken else '')
    for where, text in found: print(f'{where}: no Indonesian for {text!r}')
    for text in sorted(unused): print(f'note: english_ok.txt no longer needs {text!r}')
    if found or broken: sys.exit(f'{len(found)} interface texts without Indonesian, {len(broken)} broken entries. See the top of tools/l10n/check_id.py.')
    print('Indonesian: ok')
