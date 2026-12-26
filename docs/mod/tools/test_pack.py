"""pack.py 的测试。在仓库里还会核对它和应用用的是不是同一套规则

python3 -B -m unittest discover -s docs/mod/tools -p 'test_*.py'
"""
import contextlib
import io
import json
import os
import re
import sys
import tempfile
import threading
import unittest
import zipfile
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from unittest import mock

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import pack  # noqa: E402

pack.CHINESE = False
HEADER = '/**\n * @neri 1\n * @id com.example.test\n * @name %name%\n * @version 1.0.0\n */\n'
ROOT = HERE.parents[2]
KOTLIN = ROOT / 'modules/mod/src/main/java/moe/ouom/neriplayer/mod'
EXAMPLES = ROOT / 'np-submodule/NeriPlayer-Core/mod/examples'


def mod(**changes):
    files = {
        'mod.js': HEADER + "import { hello } from './lib/hello.js'\nneri.menu({ id: 'a', title: neri.t('name'), onClick: hello })\n",
        'lib/hello.js': "export const hello = () => neri.ui.toast(neri.t('menu.hello'))\n",
        'i18n/zh.json': '{ "name": "测试", "menu": { "hello": "你好" } }',
        'i18n/en.json': '{ "name": "Test", "menu": { "hello": "Hello" } }',
    }
    files.update({path.replace('__', '/').replace('_js', '.js').replace('_json', '.json').replace('_agsl', '.agsl'): text for path, text in changes.items()})
    return {path: text if isinstance(text, bytes) else text.encode() for path, text in files.items() if text is not None}


def found(files, fatal=None):
    return [f'{problem.file}:{problem.line} {problem.text}' for problem in pack.check(files) if fatal is None or problem.fatal == fatal]


class CheckTest(unittest.TestCase):
    def test_a_good_package_has_no_problems(self):
        self.assertEqual([], found(mod()))

    def test_imports_are_followed(self):
        entry = HEADER + '''import { hello, bye as later } from './lib/hello.js'
import './lib/hello'
import x from 'axios'
import words from './i18n/zh.json'
import cover from './cover.png'
export { hello } from "/lib/Hello.js"
const late = () => import('../outside.js')
'''
        self.assertEqual([
            'mod.js:7 lib/hello.js does not export bye',
            'mod.js:8 there is no lib/hello. Did you mean lib/hello.js?',
            'mod.js:9 "axios" is not a file of the package. Those start with ./, ../ or /',
            'mod.js:10 texts in i18n are read with neri.t and cannot be imported',
            'mod.js:11 cover.png cannot be imported, use its path or neri.assets',
            'mod.js:12 there is no lib/Hello.js. Did you mean lib/hello.js?',
            'mod.js:13 "../outside.js" is not a file of the package. Those start with ./, ../ or /',
        ], found({**mod(), 'mod.js': entry.encode(), 'cover.png': b'x'}))

    def test_words_in_comments_strings_and_patterns_are_left_alone(self):
        entry = HEADER + '''// import a from './gone.js'
/* import b from './gone.js' */
const text = "import c from './gone.js'"
const more = `import d from './gone.js' ${`${{ a: "}" }.a}` + '`'} import e from './gone.js'`
const pattern = /import f from '.\\/gone.js'["'`/]/.test(text) ? 4 / 2 / 1 : 0
const settings = { import: 1, t: 2 }
other.neri.t('gone'); neri.t('gone.' + more); neri.tt('gone')
'''
        self.assertEqual([], found(mod(mod_js=entry)))
        masked = pack.mask(entry)
        self.assertEqual((len(entry), entry.count('\n')), (len(masked), masked.count('\n')))

    def test_exports_are_counted_or_given_up(self):
        def exports(source):
            return pack.Script('a.js', source).exports()
        self.assertEqual({'a', 'b', 'c', 'D', 'e', 'g', 'default'}, exports(
            'export const a = 1\nexport async function b() {}\nexport function* c() {}\nexport class D {}\nconst e = 1, f = 2\nexport { e, f as g }\nexport default 1'))
        self.assertIsNone(exports("export * from './b.js'"))
        self.assertIsNone(exports('export const { a, b } = c'))
        self.assertIsNone(exports('export const a = [1, 2], b = 3'))
        self.assertEqual({'a', 'b'}, exports('export const a = (x, y) => [x, y]\nexport function b(x, y) { return x, y }'))

    def test_texts_that_are_missing_are_named_with_their_place(self):
        files = mod(lib__hello_js="export const hello = () => [neri.t('menu.helo'), neri.t('menu.hello', { a: 1 })]\nneri.assets.text('./data/a.txt')\n",
                    i18n__en_json='{ "name": "Test" }')
        self.assertEqual([
            'i18n/en.json:0 not translated yet: menu.hello',
            'lib/hello.js:1 menu.helo is not in i18n',
            'lib/hello.js:2 there is no ./data/a.txt in the package',
        ], found(files))
        self.assertEqual([], found(files, fatal=True))

    def test_broken_files_are_named_with_their_line(self):
        self.assertEqual(['data/a.json:2 is not valid JSON: Expecting value: line 2 column 8 (char 9)'], found(mod(data__a_json='{\n  "a": }')))
        self.assertEqual(['i18n/en.json:0 list is not a text', 'i18n/en.json:0 not translated yet: menu.hello, name'], found(mod(i18n__en_json='{ "list": [1] }')))
        self.assertEqual(['lib/bad.js:2 is not UTF-8, save it as UTF-8'], found(mod(lib__bad_js=b'const a = 1\nconst b = "\xff"')))

    def test_the_manifest_is_read(self):
        def of(*lines):
            return found(mod(mod_js='/**\n' + ''.join(f' * {line}\n' for line in lines) + ' */\n'))
        self.assertEqual(['mod.js:1 has to begin with the comment that holds the manifest'], found(mod(mod_js="neri.t('name')")))
        self.assertEqual([
            'mod.js:1 the manifest needs @name', 'mod.js:2 the manifest needs @neri 1', 'mod.js:3 @id "Test" has to look like com.example.my-mod',
            'mod.js:4 @update has to be an https address', 'mod.js:2 without @version users cannot tell whether there is an update',
        ], of('@neri one', '@id Test', '@update http://example.com/a.zip'))
        good = ('@neri 1', '@id a.b', '@name:en Test', '@name Test', '@version 1')
        self.assertEqual(['mod.js:7 gone.title is not in i18n'], of(*good, '@setting {"key":"a","type":"switch","title":"%gone.title%"}'))
        self.assertEqual(['mod.js:7 a setting needs key, title and type (button select slider switch text)'], of(*good, '@setting {"key":"a","type":"check","title":"A"}'))
        self.assertIn('is not followed by valid JSON', of(*good, '@setting {key: 1}')[0])

    def test_names_and_sizes_have_limits(self):
        self.assertEqual([], [path for path in ('mod.js', 'lib/api.js', 'assets/封面 1.png', 'a/b/c/d/e/f/g/h.txt', 'lib/a.b-c_d.js') if pack.path_problem(path)])
        for path in ('a/../b.js', 'a//b.js', '/a.js', 'a?.png', 'a /b.png', 'a./b.png', 'lib/名字.js', '.a/b.js', 'a/b/c/d/e/f/g/h/i.txt', 'a' * 158 + '.js'):
            self.assertTrue(pack.path_problem(path), path)
        self.assertEqual(['mod.js:0 is missing. The app starts with it, and it belongs at the top level'], found({'lib/a.js': b''}))
        self.assertEqual(['lib/Hello.js:0 differs from lib/hello.js only in case, one would overwrite the other'], found(mod(lib__Hello_js='')))
        self.assertEqual(['.:0 601 files, at most 512'], found({**mod(), **{f'data/{index}.txt': b'' for index in range(597)}}))
        with mock.patch.multiple(pack, MAX_FILE_BYTES=300, MAX_TOTAL_BYTES=700, MAX_SCRIPT_BYTES=150):
            shown = ' '.join(found({**mod(), 'data/big.txt': b'x' * 500}))
        for expected in ('data/big.txt:0 a file has at most 16 MB', 'B together, at most 32 MB', 'B of scripts, at most 6 MB'):
            self.assertIn(expected, shown)

    @unittest.skipUnless(KOTLIN.is_dir(), 'only in the repository')
    def test_the_rules_are_those_of_the_app(self):
        paths = (KOTLIN / 'pack/PackPaths.kt').read_text(encoding='utf-8')
        code, material = (re.search(rf'private val {name} = setOf\((.*?)\)', paths, re.S)[1] for name in ('code', 'material'))
        self.assertEqual(pack.IMPORTABLE, set(re.findall(r'"(\w+)"', code)))
        self.assertEqual(pack.MATERIAL, set(re.findall(r'"(\w+)"', material)))
        self.assertEqual((pack.MAX_PATH_CHARS, pack.MAX_DEPTH), tuple(int(re.search(rf'{name} = (\d+)', paths)[1]) for name in ('MAX_CHARS', 'MAX_DEPTH')))
        self.assertIn(f'Regex("{pack.CLUTTER.pattern}"'.replace('\\', '\\\\'), paths)
        package = (KOTLIN / 'pack/ModPackage.kt').read_text(encoding='utf-8')
        manifest = (KOTLIN / 'manifest/ModManifestParser.kt').read_text(encoding='utf-8')
        self.assertIn(f'MAX_FILES = {pack.MAX_FILES}\n', package)
        self.assertIn('MAX_FILE_BYTES = 16 * 1024 * 1024', package)
        self.assertIn('MAX_TOTAL_BYTES = 32 * 1024 * 1024', package)
        self.assertIn('MAX_SCRIPT_CHARS = 2 * 1024 * 1024', manifest)
        self.assertIn('BYTES_PER_CHAR = 3L', package)
        self.assertEqual(pack.MAX_SCRIPT_BYTES, 3 * 2 * 1024 * 1024)
        self.assertIn(f'Regex("""{pack.TAG.pattern}""")', manifest)
        self.assertIn(f'Regex("{pack.IDENTIFIER.pattern}")'.replace('\\', '\\\\'), manifest)
        types = re.search(r'enum class ModSettingType[^{]*\{(.*?)\}', (KOTLIN / 'manifest/ModManifest.kt').read_text(encoding='utf-8'), re.S)[1]
        self.assertEqual(pack.SETTING_TYPES, {name.lower() for name in re.findall(r'\b([A-Z][a-z]+)\b(?=\s*[,;\n]|$)', types)})

    @unittest.skipUnless(KOTLIN.is_dir(), 'only in the repository')
    def test_the_examples_are_clean(self):
        folders = [path for path in EXAMPLES.iterdir() if path.is_dir()]
        self.assertGreaterEqual(len(folders), 4)
        for folder in folders:
            files, skipped = pack.read_mod(folder)
            self.assertEqual(([], []), (found(files), skipped), folder.name)


class PackTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name).resolve()
        self.source = self.root / 'hello'
        for path, content in mod().items():
            self.write(path, content)

    def write(self, path, content):
        target = self.source / path
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(content if isinstance(content, bytes) else content.encode())

    def run_script(self, *arguments):
        shown = io.StringIO()
        with contextlib.redirect_stdout(shown):
            code = pack.main([str(self.source), *arguments])
        return code, shown.getvalue()

    def test_the_same_files_make_the_same_zip(self):
        for path in ('.git/config', 'node_modules/a/index.js', 'neri-mod.d.ts', 'jsconfig.json', 'notes.docx', '__MACOSX/._mod.js'):
            self.write(path, 'x')
        code, shown = self.run_script()
        output = self.root / 'hello.zip'
        self.assertEqual(0, code)
        self.assertIn('left out: notes.docx', shown)
        with zipfile.ZipFile(output) as zipped:
            self.assertEqual(sorted(mod()), zipped.namelist())
            self.assertEqual({(1980, 1, 1, 0, 0, 0)}, {entry.date_time for entry in zipped.infolist()})
        first = output.read_bytes()
        for path in mod():
            os.utime(self.source / path, (1, 1))
        self.run_script()
        self.assertEqual(first, output.read_bytes())
        self.assertEqual([output, self.source], sorted(self.root.iterdir(), key=lambda path: path.name, reverse=True))

        # 别人打的包外面套着一层，压缩方式也不同，指纹还是一样
        other = self.root / 'other.zip'
        with zipfile.ZipFile(other, 'w') as zipped:
            for path, content in reversed(mod().items()):
                zipped.writestr(f'hello-main/{path}', content)
        shown = io.StringIO()
        with contextlib.redirect_stdout(shown):
            self.assertEqual(0, pack.main([str(other), '--check']))
        self.assertIn(pack.fingerprint(mod()), shown.getvalue())

    def test_the_fingerprint_is_the_one_of_the_app(self):
        # ModPackageTest 里用的是同样的三个文件
        files = {'mod.js': b'a', 'lib/b.js': b'bb', 'assets/\u5c01\u9762.png': b'ccc'}
        self.assertEqual('1a3e3fb5c374c617acb097114dfb02b92e226d20fb8c927cb2ddf308a346eea1', pack.fingerprint(files))

    def test_nothing_is_written_when_something_is_wrong(self):
        self.write('lib/hello.js', '')
        code, shown = self.run_script()
        self.assertEqual((1, False), (code, (self.root / 'hello.zip').exists()))
        self.assertIn('error  mod.js:7  lib/hello.js does not export hello', shown)
        self.write('lib/hello.js', 'export const hello = 1')
        self.assertEqual((0, False), (self.run_script('--check')[0], (self.root / 'hello.zip').exists()))

    def test_odd_archives_are_refused(self):
        bomb = self.root / 'bomb.zip'
        with zipfile.ZipFile(bomb, 'w', zipfile.ZIP_DEFLATED) as zipped:
            zipped.writestr('mod.js', b'x' * (33 * 1024 * 1024))
        with self.assertRaisesRegex(pack.BadPackage, '32 MB'):
            pack.read_mod(bomb)
        (self.root / 'text.zip').write_text('no zip')
        with self.assertRaises(pack.BadPackage):
            pack.read_mod(self.root / 'text.zip')
        with self.assertRaises(pack.BadPackage):
            pack.read_mod(self.root / 'nothing')

    def test_the_phone_gets_the_new_zip(self):
        done = mock.Mock(returncode=0, stdout='', stderr='')
        with mock.patch.object(pack, 'find_adb', return_value='adb'), mock.patch.object(pack.subprocess, 'run', return_value=done) as run:
            self.assertEqual(0, self.run_script('--phone', 'serial-1')[0])
            self.run_script('--phone')
        output = str(self.root / 'hello.zip')
        self.assertEqual([['adb', '-s', 'serial-1', 'push', output, '/sdcard/Download/hello.zip'], ['adb', 'push', output, '/sdcard/Download/hello.zip']],
                         [call.args[0] for call in run.call_args_list])

    def test_watching_packs_once_for_each_change(self):
        rounds = []

        def sleep(seconds):
            if seconds < 0.5:
                return
            rounds.append(1)
            if len(rounds) == 3:
                self.write('lib/hello.js', 'export const hello = 22')
            if len(rounds) == 6:
                raise KeyboardInterrupt
        with mock.patch.object(pack.time, 'sleep', sleep):
            _, shown = self.run_script('--watch')
        self.assertEqual(2, shown.count('fingerprint'))

    def test_live_sends_what_changed(self):
        with FakePhone() as phone:
            self.write('assets/a.png', b'\x00\x01')
            live = pack.Live(phone.address, 'secret')
            files, _ = pack.read_mod(self.source)
            phone.answers = [{'status': 'waiting', 'next': 'Approve it'}]
            self.assertEqual('waiting: Approve it', live.send(files))
            self.assertIn('installed', live.send(files))
            self.assertEqual([['i18n/en.json', 'i18n/zh.json', 'lib/hello.js', 'mod.js']] * 2 + [['assets/a.png']],
                             [sorted(call['arguments']['files']) for call in phone.calls])
            self.assertEqual({'base64': 'AAE='}, phone.calls[-1]['arguments']['files']['assets/a.png'])
            self.assertEqual([None, None, 'com.example.test'], [call['arguments'].get('id') for call in phone.calls])

            phone.calls.clear()
            self.assertEqual('nothing changed', live.send(files))
            changed = {**files, 'lib/hello.js': b'export const hello = 2'}
            del changed['assets/a.png']
            phone.answers = [{'status': 'installed', 'problems': [{'file': 'lib/hello.js', 'line': 1, 'message': 'odd'}], 'logs': [{'level': 'error', 'message': 'broke'}, {'level': 'info', 'message': 'fine'}]}]
            live.send(changed)
            self.assertEqual([('mod_write', ['lib/hello.js']), ('mod_delete_file', None)], [(call['name'], list(call['arguments'].get('files', {})) or None) for call in phone.calls])
            self.assertEqual('installed\n  lib/hello.js:1  odd\n  log error  broke', live.explain(
                {'status': 'installed', 'problems': [{'file': 'lib/hello.js', 'line': 1, 'message': 'odd'}], 'logs': [{'level': 'error', 'message': 'broke'}, {'level': 'info', 'message': 'fine'}]}))
            with self.assertRaisesRegex(pack.BadPackage, 'token'):
                pack.Live(phone.address, 'wrong').send(files)
        with self.assertRaisesRegex(pack.BadPackage, 'reach'):
            live.send(files)

    def test_live_sends_an_asset_with_the_code_that_reads_it(self):
        reader = b"export const data = () => neri.assets.bytes('./assets/data.bin')\nexport const other = name => neri.assets.bytes('assets/' + name)"
        files = {**mod(lib__hello_js=reader), 'assets/data.bin': b'12', 'assets/late.bin': b'3', 'assets/note.md': b'x'}
        with FakePhone() as phone:
            live = pack.Live(phone.address, 'secret')
            live.send(files)
            self.assertEqual([True, False], ['assets/data.bin' in call['arguments']['files'] for call in phone.calls])
            self.assertEqual(['assets/late.bin', 'assets/note.md'], sorted(phone.calls[1]['arguments']['files']))
            phone.calls.clear()
            live.send({**files, 'lib/hello.js': reader + b'\n'})
            self.assertEqual([['lib/hello.js']], [list(call['arguments']['files']) for call in phone.calls], 'it is there already')

            phone.calls.clear()
            phone.answers = [{'status': 'rejected', 'problems': [{'file': 'lib/hello.js', 'line': 1, 'message': 'There is no file'}]}]
            with mock.patch.object(pack.Live, 'BATCH_BYTES', 10):
                self.assertIn('assets/data.bin cannot be sent', pack.Live(phone.address, 'secret').send(files))


class FakePhone:
    """和应用里的 MCP 服务一样回答"""

    def __enter__(self):
        phone = self
        self.calls, self.answers = [], []

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                body = json.loads(self.rfile.read(int(self.headers['Content-Length'])))
                if self.headers['Authorization'] != 'Bearer secret':
                    self.send_response(401)
                    self.end_headers()
                    return
                phone.calls.append(body['params'])
                result = phone.answers.pop(0) if phone.answers else {'status': 'installed'}
                answer = json.dumps({'jsonrpc': '2.0', 'id': 1, 'result': {'content': [{'type': 'text', 'text': ''}], 'structuredContent': result}}).encode()
                self.send_response(200)
                self.send_header('Content-Length', str(len(answer)))
                self.end_headers()
                self.wfile.write(answer)

            def log_message(self, *_):
                pass
        self.server = HTTPServer(('127.0.0.1', 0), Handler)
        self.address = f'http://127.0.0.1:{self.server.server_port}/mcp'
        threading.Thread(target=self.server.serve_forever, daemon=True).start()
        return self

    def __exit__(self, *_):
        self.server.shutdown()
        self.server.server_close()


if __name__ == '__main__':
    unittest.main()
