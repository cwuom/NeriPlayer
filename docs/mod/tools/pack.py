#!/usr/bin/env python3
"""检查 NeriPlayer 模组的文件夹，打包成可以安装的 ZIP。只用到 Python 自带的库，需要 3.9 或更高版本。

Checks the folder of a NeriPlayer mod and packs it into a ZIP that is ready to install.
Needs Python 3.9 or later and nothing else.

  python3 pack.py my-mod                    check, then write my-mod.zip
  python3 pack.py my-mod --check            only check. A .zip can be checked too
  python3 pack.py my-mod --watch            pack again after every save
  python3 pack.py my-mod --watch --phone    and send it to Download on the phone with adb
  python3 pack.py my-mod --live http://192.168.1.20:8765/mcp
                                            put every save straight into the app, see packages.md, section 7
"""
from __future__ import annotations

import argparse
import base64
import getpass
import hashlib
import json
import locale
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request
import zipfile
from pathlib import Path
from typing import NamedTuple

# 下面这些和应用里的规则一致，test_pack.py 会拿应用的源码核对
ENTRY = 'mod.js'
IMPORTABLE = {'js', 'json', 'agsl', 'glsl', 'svg', 'html', 'css', 'txt'}
MATERIAL = {'png', 'jpg', 'jpeg', 'webp', 'gif', 'avif', 'mp3', 'ogg', 'opus', 'm4a', 'aac', 'wav', 'flac', 'ttf', 'otf',
            'md', 'csv', 'lrc', 'xml', 'bin', 'dat'}
MAX_PATH_CHARS = 160
MAX_DEPTH = 8
MAX_FILES = 512
MAX_FILE_BYTES = 16 * 1024 * 1024
MAX_TOTAL_BYTES = 32 * 1024 * 1024
MAX_SCRIPT_BYTES = 6 * 1024 * 1024
MAX_TEXT_BYTES = 256 * 1024

CLUTTER = re.compile(r'(^|/)(\.[^./]|__MACOSX|node_modules|Thumbs\.db|desktop\.ini)', re.I)
TOOL_FILES = {'jsconfig.json', 'package.json', 'package-lock.json'}
SCRIPT_SEGMENT = re.compile(r'[A-Za-z0-9_][A-Za-z0-9_.-]*')
IDENTIFIER = re.compile(r'[a-z0-9][a-z0-9_-]*(\.[a-z0-9_-]+)+')
TAG = re.compile(r'^\s*\*?\s*@([\w.:-]+)(?:\s+(.*?))?\s*$')
WORD_KEY = re.compile(r'%([\w.-]+)%')
SETTING_TYPES = {'switch', 'select', 'slider', 'text', 'button'}


def speaks_chinese() -> bool:
    named = os.environ.get('LC_ALL') or os.environ.get('LC_MESSAGES') or os.environ.get('LANG') or ''
    if named in ('', 'C', 'C.UTF-8', 'POSIX'):
        named = locale.getlocale()[0] or ''
    return named.lower().startswith(('zh', 'chinese'))


CHINESE = speaks_chinese()


def say(chinese: str, english: str) -> str:
    return chinese if CHINESE else english


class Problem(NamedTuple):
    """fatal 的装不上或者一定会出错，其余只是提醒"""
    file: str
    line: int
    text: str
    fatal: bool = True

    def __str__(self) -> str:
        kind = say('错误', 'error') if self.fatal else say('提醒', 'note')
        place = f'{self.file}:{self.line}' if self.line else self.file
        return f'{kind}  {place}  {self.text}'


class BadPackage(Exception):
    pass


def extension(path: str) -> str:
    name = path.rsplit('/', 1)[-1]
    return name.rsplit('.', 1)[1].lower() if '.' in name else ''


def is_clutter(path: str) -> bool:
    return bool(CLUTTER.search(path)) or path.lower().endswith('.d.ts') or path.rsplit('/', 1)[-1] in TOOL_FILES


# ---- 读文件 ----

def read_folder(folder: Path) -> tuple[dict[str, bytes], list[str]]:
    """返回会装进去的文件，和因为种类不认识而留在外面的"""
    files, skipped, total = {}, [], 0
    for parent, folders, names in os.walk(folder):
        here = Path(parent)
        folders[:] = sorted(name for name in folders if not is_clutter((here / name).relative_to(folder).as_posix()))
        for name in sorted(names):
            source = here / name
            path = source.relative_to(folder).as_posix()
            if is_clutter(path):
                continue
            if extension(path) not in IMPORTABLE | MATERIAL:
                skipped.append(path)
                continue
            total += source.stat().st_size
            if total > 4 * MAX_TOTAL_BYTES or len(files) > 4 * MAX_FILES:
                raise BadPackage(say('文件太多或者太大，这里真的是模组的文件夹吗？', 'too many or too large files, is this really the folder of a mod?'))
            files[path] = source.read_bytes()
    return files, skipped


def read_archive(archive: Path) -> tuple[dict[str, bytes], list[str]]:
    files, skipped, room = {}, [], MAX_TOTAL_BYTES
    try:
        with zipfile.ZipFile(archive) as zipped:
            for entry in zipped.infolist():
                path = entry.filename.replace('\\', '/')
                path = path[2:] if path.startswith('./') else path
                if entry.is_dir() or is_clutter(path):
                    continue
                with zipped.open(entry) as stream:
                    content = stream.read(room + 1)
                room -= len(content)
                if room < 0:
                    raise BadPackage(say('解开以后超过 32 MB', 'more than 32 MB when unpacked'))
                if extension(path) in IMPORTABLE | MATERIAL:
                    files[path] = content
                else:
                    skipped.append(path)
    except (zipfile.BadZipFile, RuntimeError) as error:
        raise BadPackage(f'{archive}: {error}') from error
    outer = next(iter(files), '').split('/')[0] + '/'
    if ENTRY not in files and outer + ENTRY in files and all(path.startswith(outer) for path in files):
        files = {path[len(outer):]: content for path, content in files.items()}
    return files, skipped


def read_mod(source: Path) -> tuple[dict[str, bytes], list[str]]:
    if source.is_dir():
        return read_folder(source)
    if source.is_file():
        return read_archive(source)
    raise BadPackage(say(f'没有找到 {source}', f'there is no {source}'))


# ---- 看懂一点 JavaScript：只够找出 import、export 和写死的键 ----

REGEX_AFTER = {'return', 'typeof', 'case', 'in', 'of', 'delete', 'void', 'throw', 'new', 'else', 'do', 'await', 'yield'}


def mask(source: str) -> str:
    """长度不变：注释和正则换成空格，字符串的内容换成 _，这样查找时不会把它们当成代码"""
    out, index, nested, size = list(source), 0, [], len(source)

    def blank(start: int, end: int, filler: str) -> None:
        for position in range(start, min(end, size)):
            if out[position] != '\n':
                out[position] = filler

    def template(start: int) -> int:
        position = start
        while position < size:
            if source[position] == '\\':
                position += 2
            elif source[position] == '`':
                blank(start, position, '_')
                return position + 1
            elif source.startswith('${', position):
                blank(start, position, '_')
                nested.append(0)
                return position + 2
            else:
                position += 1
        blank(start, size, '_')
        return size

    while index < size:
        char = source[index]
        if source.startswith('//', index):
            end = source.find('\n', index)
            end = size if end < 0 else end
            blank(index, end, ' ')
            index = end
        elif source.startswith('/*', index):
            end = source.find('*/', index + 2)
            end = size if end < 0 else end + 2
            blank(index, end, ' ')
            index = end
        elif char in '\'"':
            end = index + 1
            while end < size and source[end] not in (char, '\n'):
                end += 2 if source[end] == '\\' else 1
            blank(index + 1, end, '_')
            index = end + 1
        elif char == '`':
            index = template(index + 1)
        elif char == '/' and starts_regex(out, index):
            end = regex_end(source, index)
            blank(index, end, ' ')
            index = end
        else:
            if nested and char == '{':
                nested[-1] += 1
            elif nested and char == '}':
                if nested[-1] == 0:
                    nested.pop()
                    index = template(index + 1)
                    continue
                nested[-1] -= 1
            index += 1
    return ''.join(out)


def starts_regex(before: list[str], index: int) -> bool:
    position = index - 1
    while position >= 0 and before[position].isspace():
        position -= 1
    if position < 0:
        return True
    if before[position].isalnum() or before[position] in '_$':
        start = position
        while start >= 0 and (before[start].isalnum() or before[start] in '_$'):
            start -= 1
        return ''.join(before[start + 1:position + 1]) in REGEX_AFTER
    return before[position] not in ')]}\'"`'


def regex_end(source: str, index: int) -> int:
    in_class, position = False, index + 1
    while position < len(source) and source[position] != '\n':
        char = source[position]
        if char == '\\':
            position += 1
        elif char == '[':
            in_class = True
        elif char == ']':
            in_class = False
        elif char == '/' and not in_class:
            return position + 1
        position += 1
    return index + 1


IMPORT = re.compile(r'''(?<![\w$.])(?:import|export)\b(?P<names>[^'"`;()=]*?)\bfrom\s*(?P<quote>['"])|(?<![\w$.])import\s*\(?\s*(?P<bare>['"])''')
EXPORT = re.compile(r'(?<![\w$.])export\s+(?:(?P<default>default)\b|(?:async\s+)?(?:function\s*\*?|class|const|let|var)\s*(?P<name>[\w$]+|[{\[])|(?P<list>\{[^}]*\})|(?P<star>\*))')


class Script:
    def __init__(self, path: str, source: str):
        self.path, self.source, self.code = path, source, mask(source)

    def line(self, offset: int) -> int:
        return self.source.count('\n', 0, offset) + 1

    def quoted(self, offset: int) -> str:
        """[offset] 是开头的引号"""
        end = self.code.find(self.code[offset], offset + 1)
        return self.source[offset + 1:end]

    def imports(self):
        """引用的写法、第几行、大括号里要的名字"""
        for found in IMPORT.finditer(self.code):
            quote = found.start('quote') if found['quote'] else found.start('bare')
            wanted = re.search(r'\{([^}]*)\}', found['names'] or '')
            names = [name.split(' as ')[0].strip() for name in wanted[1].split(',')] if wanted else []
            yield self.quoted(quote), self.line(found.start()), [name for name in names if name]

    def exports(self) -> set[str] | None:
        """数不清时为空，那时不检查名字"""
        names = set()
        for found in EXPORT.finditer(self.code):
            if found['star'] or (found['name'] or '')[:1] in ('{', '['):
                return None
            if found['name'] and self.declares_more(found.end('name')):
                return None
            if found['default']:
                names.add('default')
            elif found['name']:
                names.add(found['name'])
            else:
                names.update(name.split(' as ')[-1].strip() for name in found['list'][1:-1].split(','))
        return names

    def declares_more(self, offset: int) -> bool:
        """`export const a = 1, b = 2`"""
        depth = 0
        for char in self.code[offset:]:
            if depth == 0 and char in ',;\n':
                return char == ','
            depth += (char in '([{') - (char in ')]}')
            if depth < 0:
                return False
        return False

    def calls(self, pattern: str):
        """第一个参数是写死的字符串的那些调用"""
        for found in re.finditer(pattern + r'''\s*\(\s*(['"])''', self.code):
            quote = found.end() - 1
            end = self.code.find(self.code[quote], quote + 1)
            if re.match(r'\s*[,)]', self.code[end + 1:end + 40]):
                yield self.source[quote + 1:end], self.line(found.start())

    def assets(self):
        """直接写明路径去读的素材：写法、哪个文件、第几行"""
        for written, line in self.calls(r'(?<![\w$.])neri\s*\.\s*assets\s*\.\s*(?:text|json|bytes)'):
            yield written, re.sub(r'^(\.?/)+', '', written), line


# ---- 检查 ----

def path_problem(path: str) -> str | None:
    segments = path.split('/')
    if len(path) > MAX_PATH_CHARS:
        return say(f'路径最长 {MAX_PATH_CHARS} 个字符', f'a path has at most {MAX_PATH_CHARS} characters')
    if len(segments) > MAX_DEPTH:
        return say(f'文件夹最多 {MAX_DEPTH} 层', f'at most {MAX_DEPTH} folders deep')
    if any(name in ('', '.', '..') for name in segments):
        return say('路径里不能有 .. 和空的文件夹名', 'no empty folders, . or ..')
    if any(char < ' ' or char in '\\:*?"<>|\x7f' for char in path):
        return say('文件名里不能有 \\ : * ? " < > |', 'no \\ : * ? " < > | in names')
    if any(name != name.strip() or name.endswith('.') for name in segments):
        return say('名字两头不能有空格，末尾不能是点', 'no spaces at the ends of a name and no dot at the end')
    if extension(path) == 'js' and not all(SCRIPT_SEGMENT.fullmatch(name) for name in segments):
        return say('脚本的路径只能用英文字母、数字、_ . -', 'only letters, digits, _ . - in the path of a script')
    return None


def check_files(files: dict[str, bytes]) -> list[Problem]:
    problems = [Problem(path, 0, problem) for path in files if (problem := path_problem(path))]
    if ENTRY not in files:
        problems.append(Problem(ENTRY, 0, say('没有这个文件，应用从它开始运行。它要放在最外面一层', 'is missing. The app starts with it, and it belongs at the top level')))
    known: dict[str, str] = {}
    for path in files:
        other = known.setdefault(path.lower(), path)
        if other != path:
            problems.append(Problem(path, 0, say(f'和 {other} 只差大小写，在电脑上解开时会互相覆盖', f'differs from {other} only in case, one would overwrite the other')))
    problems += [Problem(path, 0, say('一个文件最大 16 MB', 'a file has at most 16 MB')) for path, content in files.items() if len(content) > MAX_FILE_BYTES]
    total = sum(map(len, files.values()))
    if len(files) > MAX_FILES:
        problems.append(Problem('.', 0, say(f'有 {len(files)} 个文件，最多 {MAX_FILES} 个', f'{len(files)} files, at most {MAX_FILES}')))
    if total > MAX_TOTAL_BYTES:
        problems.append(Problem('.', 0, say(f'一共 {size_of(total)}，最多 32 MB', f'{size_of(total)} together, at most 32 MB')))
    scripts = sum(len(content) for path, content in files.items() if extension(path) == 'js')
    if scripts > MAX_SCRIPT_BYTES:
        problems.append(Problem('.', 0, say(f'脚本一共 {size_of(scripts)}，最多 6 MB', f'{size_of(scripts)} of scripts, at most 6 MB')))
    return problems


def read_texts(files: dict[str, bytes]) -> tuple[dict[str, str], list[Problem]]:
    texts, problems = {}, []
    for path, content in files.items():
        if extension(path) not in IMPORTABLE:
            continue
        try:
            texts[path] = content.decode('utf-8-sig')
        except UnicodeDecodeError as error:
            line = content.count(b'\n', 0, error.start) + 1
            problems.append(Problem(path, line, say('不是 UTF-8 编码，请另存为 UTF-8', 'is not UTF-8, save it as UTF-8')))
    return texts, problems


def check_json(texts: dict[str, str]) -> tuple[dict[str, dict[str, str]], list[Problem]]:
    """顺便把翻译摊平，{'zh': {'login.title': '登录'}}"""
    words: dict[str, dict[str, str]] = {}
    problems = []

    def collect(prefix: str, group: dict, into: dict[str, str]) -> str | None:
        for name, value in group.items():
            if isinstance(value, dict):
                if (wrong := collect(f'{prefix}{name}.', value, into)):
                    return wrong
            elif isinstance(value, list):
                return prefix + name
            else:
                into[prefix + name] = str(value)
        return None

    for path, text in texts.items():
        if extension(path) != 'json':
            continue
        try:
            value = json.loads(text)
        except ValueError as error:
            problems.append(Problem(path, getattr(error, 'lineno', 0), say(f'不是正确的 JSON：{error}', f'is not valid JSON: {error}')))
            continue
        if path.startswith('i18n/'):
            language = path.rsplit('/', 1)[-1][:-len('.json')]
            wrong = collect('', value, words.setdefault(language, {})) if isinstance(value, dict) else '{'
            if wrong:
                problems.append(Problem(path, 0, say(f'{wrong} 不是一段文字', f'{wrong} is not a text')))
    everything = set().union(*words.values()) if words else set()
    for language, own in words.items():
        if (missing := sorted(everything - set(own))):
            shown = ', '.join(missing[:6]) + (' …' if len(missing) > 6 else '')
            problems.append(Problem(f'i18n/{language}.json', 0, say(f'还没有翻译：{shown}', f'not translated yet: {shown}'), fatal=False))
    return words, problems


def check_manifest(script: str, words: dict[str, dict[str, str]]) -> list[Problem]:
    text = script.lstrip()
    end = text.find('*/')
    if not text.startswith('/*') or end < 0:
        return [Problem(ENTRY, 1, say('开头要有一段写着清单的注释', 'has to begin with the comment that holds the manifest'))]
    first = script[:len(script) - len(text)].count('\n') + 1
    tags = [(found[1], found[2] or '', first + index) for index, line in enumerate(text[:end].split('\n')) if (found := TAG.match(line))]
    values = {name: value for name, value, _ in reversed(tags) if value}
    lines = {name: line for name, _, line in reversed(tags)}
    problems = []

    def bad(name: str, chinese: str, english: str) -> None:
        problems.append(Problem(ENTRY, lines.get(name, first), say(chinese, english)))

    if not re.fullmatch(r'\d+', values.get('neri', '')):
        bad('neri', '清单里要有 @neri 1', 'the manifest needs @neri 1')
    identity = values.get('id', '')
    if len(identity) > 64 or not IDENTIFIER.fullmatch(identity):
        bad('id', f'@id “{identity}” 要是用点连接的几段小写字母和数字，例如 com.example.my-mod', f'@id "{identity}" has to look like com.example.my-mod')
    if 'name' not in values:
        bad('name', '清单里要有 @name', 'the manifest needs @name')
    if not values.get('update', 'https://').startswith('https://'):
        bad('update', '@update 只能是 https 地址', '@update has to be an https address')
    if 'version' not in values:
        problems.append(Problem(ENTRY, lines['neri'] if 'neri' in lines else first, say('没有写 @version，用户看不出有没有更新', 'without @version users cannot tell whether there is an update'), fatal=False))
    known = set().union(*words.values()) if words else set()
    for name, value, line in tags:
        if name == 'setting':
            problems += check_setting(value, line)
        for key in WORD_KEY.findall(value) if name in ('name', 'description', 'author', 'homepage', 'setting') else ():
            if key not in known:
                problems.append(Problem(ENTRY, line, say(f'i18n 里没有 {key}', f'{key} is not in i18n'), fatal=False))
    return problems


def check_setting(value: str, line: int) -> list[Problem]:
    try:
        setting = json.loads(value)
    except ValueError as error:
        return [Problem(ENTRY, line, say(f'@setting 后面不是正确的 JSON：{error}', f'@setting is not followed by valid JSON: {error}'))]
    if not isinstance(setting, dict) or not setting.get('key') or not setting.get('title') or setting.get('type') not in SETTING_TYPES:
        types = ' '.join(sorted(SETTING_TYPES))
        return [Problem(ENTRY, line, say(f'设置项要有 key、title 和 type（{types}）', f'a setting needs key, title and type ({types})'))]
    return []


def resolve(source: str, written: str) -> str | None:
    if written.startswith('/'):
        folders = []
    elif written.startswith(('./', '../')):
        folders = source.split('/')[:-1]
    else:
        return None
    for step in written.split('/'):
        if step == '..':
            if not folders:
                return None
            folders.pop()
        elif step not in ('', '.'):
            folders.append(step)
    return '/'.join(folders)


def check_imports(script: Script, scripts: dict[str, Script], files: dict[str, bytes]) -> list[Problem]:
    problems = []
    for written, line, names in script.imports():
        target = resolve(script.path, written)
        wrong = import_problem(written, target, files)
        if wrong:
            problems.append(Problem(script.path, line, wrong))
        elif target in scripts and names and (exported := scripts[target].exports()) is not None:
            missing = [name for name in names if name not in exported]
            if missing:
                problems.append(Problem(script.path, line, say(f'{target} 里没有 export {", ".join(missing)}', f'{target} does not export {", ".join(missing)}')))
    return problems


def import_problem(written: str, target: str | None, files: dict[str, bytes]) -> str | None:
    if target is None:
        return say(f'“{written}” 不是包里的文件。包里的写法是 ./、../ 或 / 开头', f'"{written}" is not a file of the package. Those start with ./, ../ or /')
    if target not in files:
        guess = next((path for path in files if path in (target + '.js', target + '/index.js') or path.lower() == target.lower()), None)
        return say(f'没有 {target}', f'there is no {target}') + (say(f'，是不是 {guess}？', f'. Did you mean {guess}?') if guess else '')
    if target.startswith('i18n/'):
        return say('i18n 里的文字用 neri.t 取，不能 import', 'texts in i18n are read with neri.t and cannot be imported')
    if extension(target) not in IMPORTABLE:
        return say(f'{target} 不能 import，用路径或者 neri.assets', f'{target} cannot be imported, use its path or neri.assets')
    if extension(target) != 'js' and len(files[target]) > MAX_TEXT_BYTES:
        return say(f'{target} 超过 256 KB，用 neri.assets 读', f'{target} has more than 256 KB, read it with neri.assets')
    return None


def check(files: dict[str, bytes]) -> list[Problem]:
    problems = check_files(files)
    texts, unreadable = read_texts(files)
    words, broken = check_json(texts)
    problems += unreadable + broken
    scripts = {path: Script(path, text) for path, text in texts.items() if extension(path) == 'js'}
    if ENTRY in texts:
        problems += check_manifest(texts[ENTRY], words)
    keys = set().union(*words.values()) if words else set()
    for script in scripts.values():
        problems += check_imports(script, scripts, files)
        for key, line in script.calls(r'(?<![\w$.])neri\s*\.\s*t'):
            if key not in keys:
                problems.append(Problem(script.path, line, say(f'i18n 里没有 {key}', f'{key} is not in i18n'), fatal=False))
        for written, path, line in script.assets():
            if path not in files:
                problems.append(Problem(script.path, line, say(f'包里没有 {written}', f'there is no {written} in the package'), fatal=False))
    return sorted(problems, key=lambda problem: (not problem.fatal, problem.file, problem.line))


# ---- 打包 ----

def fingerprint(files: dict[str, bytes]) -> str:
    """和应用算的一样：只看有哪些文件、内容是什么，和怎么压缩、什么时候压缩没有关系"""
    lines = (f'{hashlib.sha256(files[path]).hexdigest()} {len(files[path])} {path}' for path in sorted(files, key=lambda path: path.encode('utf-16-be')))
    return hashlib.sha256('\n'.join(lines).encode()).hexdigest()


def write_archive(files: dict[str, bytes], output: Path) -> int:
    """时间、顺序和权限都固定。写完才换上去，手机或同步工具不会拿到半个文件"""
    output.parent.mkdir(parents=True, exist_ok=True)
    partial = output.with_name(output.name + '.part')
    with zipfile.ZipFile(partial, 'w') as zipped:
        for path in sorted(files):
            entry = zipfile.ZipInfo(path, date_time=(1980, 1, 1, 0, 0, 0))
            entry.compress_type = zipfile.ZIP_DEFLATED
            entry.create_system = 3
            entry.external_attr = 0o644 << 16
            zipped.writestr(entry, files[path], compresslevel=9)
    partial.replace(output)
    return output.stat().st_size


def size_of(count: int) -> str:
    return f'{count} B' if count < 1024 else f'{count / 1024:.1f} KB' if count < 1024 * 1024 else f'{count / 1024 / 1024:.1f} MB'


# ---- 交给手机 ----

def find_adb() -> str:
    for home in (os.environ.get('ANDROID_HOME'), os.environ.get('ANDROID_SDK_ROOT')):
        if home and (found := shutil.which('adb', path=str(Path(home) / 'platform-tools'))):
            return found
    found = shutil.which('adb')
    if not found:
        raise BadPackage(say('没有找到 adb。安装 Android 的 platform-tools，并把它加进 PATH', 'adb was not found. Install the Android platform-tools and add them to PATH'))
    return found


def push(output: Path, serial: str) -> str:
    target = f'/sdcard/Download/{output.name}'
    command = [find_adb(), *(['-s', serial] if serial else []), 'push', str(output), target]
    done = subprocess.run(command, capture_output=True, text=True, timeout=120)
    if done.returncode:
        raise BadPackage((done.stderr or done.stdout).strip() or 'adb push failed')
    return say(f'已传到手机的 Download/{output.name}，在模组页点从文件安装', f'sent to Download/{output.name}, install it with From a file on the mod page')


class Live:
    """通过应用的 MCP 服务直接更新。和 AI 工具走同一条路：新模组、新权限和新网站仍然要在手机上同意"""
    # 手机一次最多收 2 MB，这里算的是编码以后的大小，留一点给其余的字段
    BATCH_BYTES = 1_900_000

    def __init__(self, address: str, token: str):
        self.address, self.token, self.sent = address, token, {}

    def call(self, tool: str, arguments: dict) -> dict:
        body = json.dumps({'jsonrpc': '2.0', 'id': 1, 'method': 'tools/call', 'params': {'name': tool, 'arguments': arguments}}).encode()
        headers = {'Content-Type': 'application/json', 'Authorization': f'Bearer {self.token}'}
        try:
            with urllib.request.urlopen(urllib.request.Request(self.address, body, headers), timeout=60) as response:
                answer = json.load(response)
        except urllib.error.HTTPError as error:
            hint = {401: say('访问令牌不对', 'the access token is wrong'), 413: say('这几个文件太大，请改用 ZIP 安装', 'these files are too large, install a ZIP instead')}
            raise BadPackage(hint.get(error.code, f'HTTP {error.code}')) from error
        except (OSError, ValueError) as error:
            raise BadPackage(say(f'连不上手机：{error}', f'cannot reach the phone: {error}')) from error
        if 'error' in answer:
            raise BadPackage(answer['error'].get('message', 'unknown error') + say('。请在局域网 MCP 里打开“允许 AI 开发模组”', '. Turn on "Let AI tools develop mods" in Local network MCP'))
        result = answer['result']
        if result.get('isError'):
            raise BadPackage(result['content'][0]['text'])
        return result.get('structuredContent') or json.loads(result['content'][0]['text'])

    def send(self, files: dict[str, bytes]) -> str:
        found = re.search(r'@id\s+(\S+)', files[ENTRY].decode('utf-8', 'replace'))
        identity = found[1] if found else ''
        changed = {path: content for path, content in files.items() if self.sent.get(path) != content}
        result = {'status': say('没有变化', 'nothing changed')}
        batches = self.batches(changed)
        for batch in batches:
            # 带着 mod.js 时应用自己认得出是哪个模组，新模组也能这样装
            target = {} if ENTRY in batch else {'id': identity}
            result = self.call('mod_write', {**target, 'files': {path: self.encoded(path, files[path]) for path in batch}})
            if result.get('status') not in ('installed', 'unchanged'):
                self.sent = {}
                late = sorted(self.needed(changed) - set(batches[0]))
                hint = say(f'\n  {", ".join(late)} 太大，不能和代码一起发。请先用 ZIP 安装一次', f'\n  {", ".join(late)} cannot be sent together with the code, too large. Install a ZIP first')
                return self.explain(result) + (hint if late and result.get('status') == 'rejected' else '')
            self.sent.update({path: files[path] for path in batch})
        for path in [path for path in self.sent if path not in files]:
            result = self.call('mod_delete_file', {'id': identity, 'file': path})
            del self.sent[path]
        return self.explain(result)

    def batches(self, files: dict[str, bytes]) -> list[list[str]]:
        """代码和文字先一起走，它们互相引用。代码里写明要读的素材也跟着，不然手机会说少了文件。其余的图片和声音随后"""
        weights = {path: len(json.dumps(self.encoded(path, content))) for path, content in files.items()}
        first = [path for path in files if extension(path) in IMPORTABLE]
        room = self.BATCH_BYTES - sum(weights[path] for path in first)
        for path in sorted(self.needed(files), key=weights.get):
            if weights[path] <= room:
                first.append(path)
                room -= weights[path]
        batches, room = [first], 0
        for path in (path for path in files if path not in first):
            if weights[path] > room or len(batches) == 1:
                batches.append([])
                room = self.BATCH_BYTES
            batches[-1].append(path)
            room -= weights[path]
        return [batch for batch in batches if batch]

    @staticmethod
    def needed(files: dict[str, bytes]) -> set[str]:
        """这几个脚本写明要读、又不能算作代码的文件"""
        scripts = (Script(path, content.decode('utf-8-sig')) for path, content in files.items() if extension(path) == 'js')
        return {path for script in scripts for _, path, _ in script.assets() if path in files and extension(path) not in IMPORTABLE}

    @staticmethod
    def encoded(path: str, content: bytes):
        return content.decode('utf-8-sig') if extension(path) in IMPORTABLE else {'base64': base64.b64encode(content).decode()}

    @staticmethod
    def explain(result: dict) -> str:
        lines = [': '.join(filter(None, (result.get('status'), result.get('next'))))]
        lines += [f'  {problem["file"]}:{problem["line"]}  {problem["message"]}' for problem in result.get('problems', [])]
        lines += [f'  log {line["level"]}  {line["message"]}' for line in result.get('logs', []) if line['level'] != 'info']
        return '\n'.join(lines)


# ---- 命令行 ----

def pack(source: Path, output: Path, options: argparse.Namespace, live: Live | None) -> bool:
    files, skipped = read_mod(source)
    problems = check(files)
    for problem in problems:
        print(problem)
    if skipped:
        shown = ', '.join(skipped[:6]) + (' …' if len(skipped) > 6 else '')
        print(say(f'不会装进去：{shown}', f'left out: {shown}'))
    if any(problem.fatal for problem in problems):
        return False
    summary = say(f'{len(files)} 个文件，解开以后 {size_of(sum(map(len, files.values())))}', f'{len(files)} files, {size_of(sum(map(len, files.values())))} unpacked')
    if options.check:
        print(say(f'没有问题：{summary}', f'no errors: {summary}'))
    elif live:
        print(live.send(files))
    else:
        packed = write_archive(files, output)
        print(f'{output}  {size_of(packed)}  ({summary})')
        if options.phone is not None:
            print(push(output, options.phone))
    print(say('指纹 ', 'fingerprint ') + fingerprint(files))
    return True


def snapshot(source: Path, output: Path) -> dict[str, tuple[int, int]]:
    """只看大小和修改时间，不读内容，所以一直盯着也不费力"""
    seen = {}
    for parent, folders, names in os.walk(source):
        folders[:] = [name for name in folders if not CLUTTER.search(name)]
        for name in names:
            path = Path(parent) / name
            if path.name.startswith(output.name):
                continue
            try:
                state = path.stat()
            except FileNotFoundError:
                continue
            seen[str(path)] = (state.st_mtime_ns, state.st_size)
    return seen


def watch(source: Path, output: Path, options: argparse.Namespace, live: Live | None) -> None:
    before = None
    print(say('每次保存都会重新来一遍，按 Ctrl+C 停下', 'runs again after every save, press Ctrl+C to stop'))
    while True:
        now = snapshot(source, output)
        if now != before:
            # 编辑器可能分几次写完，等它安静下来
            time.sleep(0.2)
            before = snapshot(source, output)
            print(f'\n{time.strftime("%H:%M:%S")}')
            attempt(source, output, options, live)
        time.sleep(0.5)


def attempt(source: Path, output: Path, options: argparse.Namespace, live: Live | None) -> bool:
    try:
        return pack(source, output, options, live)
    except (BadPackage, OSError, subprocess.SubprocessError) as error:
        print(say('错误  ', 'error  ') + str(error))
        return False


def main(arguments: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('folder', type=Path, help=say('模组的文件夹，只检查时也可以是 ZIP', 'the folder of the mod, or a ZIP when only checking'))
    parser.add_argument('--output', '-o', type=Path, help=say('写到哪里，不写就放在文件夹旁边', 'where to write, next to the folder by default'))
    parser.add_argument('--check', action='store_true', help=say('只检查', 'only check'))
    parser.add_argument('--watch', action='store_true', help=say('每次保存都重新打包', 'pack again after every save'))
    parser.add_argument('--phone', nargs='?', const='', metavar='SERIAL', help=say('用 adb 传到手机', 'send it to the phone with adb'))
    parser.add_argument('--live', metavar='ADDRESS', help=say('局域网 MCP 的地址，每次保存直接更新。访问令牌从环境变量 NERI_TOKEN 读，没有时会问', 'address of Local network MCP, every save updates the app. The token is read from NERI_TOKEN or asked for'))
    options = parser.parse_args(arguments)
    source = options.folder.resolve()
    if source.is_file() and not options.check:
        parser.error(say('ZIP 只能检查，加上 --check', 'a ZIP can only be checked, add --check'))
    output = (options.output or source.parent / f'{source.name}.zip').resolve()
    live = Live(options.live, os.environ.get('NERI_TOKEN') or getpass.getpass(say('访问令牌：', 'access token: '))) if options.live else None
    if not options.watch and not live:
        return 0 if attempt(source, output, options, live) else 1
    try:
        watch(source, output, options, live)
    except KeyboardInterrupt:
        print()
    return 0


if __name__ == '__main__':
    sys.exit(main())
