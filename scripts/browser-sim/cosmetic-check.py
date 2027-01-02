#!/usr/bin/env python3
"""Runs ForkBrowserScripts.COSMETIC_SCRIPT (extracted from the Kotlin source) in headless Chromium on fake-page.html.
Needs playwright; prints PASS/FAIL per element. Usage: cosmetic-check.py [path-to-ForkBrowserPolicy.kt]"""
import http.server, os, re, sys, threading
from playwright.sync_api import sync_playwright

here = os.path.dirname(os.path.abspath(__file__))
kt = sys.argv[1] if len(sys.argv) > 1 else os.path.join(here, '../../composeApp/src/commonMain/kotlin/com/nuvio/app/features/fork/ForkBrowserPolicy.kt')
src = open(kt).read()
body = src[src.index('const val COSMETIC_SCRIPT'):]
body = body.split('\n}\n')[0]
lits = re.findall(r'"((?:[^"\\]|\\.)*)"', body)


def unescape(t):
    out, i = [], 0
    while i < len(t):
        if t[i] == '\\' and i + 1 < len(t):
            n = t[i + 1]
            out.append({'"': '"', '\\': '\\', '$': '$', 'n': '\n', 't': '\t'}.get(n, '\\' + n))
            i += 2
        else:
            out.append(t[i])
            i += 1
    return ''.join(out)


script = ''.join(unescape(l) for l in lits)
assert script.startswith('(function(){if(window.__nvCos)'), script[:60]


class H(http.server.SimpleHTTPRequestHandler):
    def __init__(self, *a, **k):
        super().__init__(*a, directory=here, **k)

    def log_message(self, *a):
        pass


def serve(host, port):
    srv = http.server.ThreadingHTTPServer((host, port), H)
    threading.Thread(target=srv.serve_forever, daemon=True).start()
    return srv


serve('127.0.0.1', 8081)
serve('127.0.0.2', 8082)


def visible(pg, sel):
    return pg.evaluate(
        "s=>{const e=document.querySelector(s);if(!e)return false;const c=getComputedStyle(e);const r=e.getBoundingClientRect();"
        "return c.display!=='none'&&c.visibility!=='hidden'&&r.width>0&&r.height>0}", sel)


bad = 0
with sync_playwright() as p:
    b = p.chromium.launch()
    c = b.new_context(viewport={'width': 412, 'height': 850}, is_mobile=True, has_touch=True)
    pg = c.new_page()
    pg.add_init_script(script)  # the app injects it at document start and again at load: both are run (it is idempotent)
    pg.goto('http://127.0.0.1:8081/fake-page.html')
    pg.evaluate(script)
    pg.wait_for_timeout(4000)
    want = {'#ad1': False, '#ad2': False, '#ad3': False, '#slot': False, '#bar': True, '#barlink': True, '#tbox': True, '#file': True, '#captcha': True, '#verify': True}
    for sel, exp in want.items():
        got = visible(pg, sel)
        ok = got == exp
        bad += 0 if ok else 1
        print('PASS' if ok else 'FAIL', sel, 'visible' if got else 'hidden', '(expected', 'visible)' if exp else 'hidden)')
    print('INFO #cookie (own-site banner, no close control):', 'visible' if visible(pg, '#cookie') else 'hidden')
    # a tapped target=_blank link to another site opens in this page view (no new window), as in 4.4.0
    popups = []
    c.on('page', lambda np: popups.append(np))
    pg.evaluate("document.querySelectorAll('[id^=ad],#bar,#cookie,#captcha,#verify').forEach(e=>e.style.display='none')")
    pg.click('#blank')
    pg.wait_for_timeout(1500)
    ok = pg.url.endswith('/host.html') and not popups
    bad += 0 if ok else 1
    print('PASS' if ok else 'FAIL', 'target=_blank link opens in the same view (url:', pg.url, ', popups:', len(popups), ')')
    pg.screenshot(path=os.path.join(os.environ.get('OUT', '/tmp'), 'cosmetic-after.png'))
    b.close()
sys.exit(1 if bad else 0)
