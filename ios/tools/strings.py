#!/usr/bin/env python3
"""维护 iOS 的界面文案。文案以中文为键, 译文能用安卓的就直接用, 两端说法保持一致。

  strings.py add < 文件            每行 `中文|English`, 有单复数时 `中文|one|other`, # 代表数字
                                   只写中文时从安卓找现成的英文, 找不到的列出来
  strings.py android               从安卓的字符串资源补译文, 只补空缺
  strings.py missing 语言 [起 止]   列出还缺译文的文案: 中文<TAB>英文
  strings.py import 语言 < 文件     写入译文, 每行 `中文<TAB>译文`, 单复数写成 `中文<TAB>one=…<TAB>other=…`
  strings.py unused 名单文件        删掉不再使用的文案, 每行一个键
  strings.py check                 检查占位符和各语言的完整度

默认处理应用自己的文案, 加 --table widgets|info|shortcuts 处理其他几份。
"""
import collections
import glob
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
TABLES = {
    "app": "ios/app/NeriPlayer/Resources/Localizable.xcstrings",
    "info": "ios/app/NeriPlayer/Resources/InfoPlist.xcstrings",
    "shortcuts": "ios/app/NeriPlayer/Resources/AppShortcuts.xcstrings",
    "widgets": "ios/app/NeriPlayerWidgets/Localizable.xcstrings",
}
# iOS 的语言代码 → 安卓的资源目录
LANGUAGES = {
    "zh-Hant": "values-b+zh+Hant", "ja": "values-ja", "ko": "values-ko", "es": "values-es", "pt": "values-pt", "fr": "values-fr",
    "de": "values-de", "it": "values-it", "ru": "values-ru", "tr": "values-tr", "id": "values-in", "vi": "values-vi", "th": "values-th",
}
SPEC = re.compile(r"%(?:(\d+)\$)?([-+ 0#]*\d*(?:\.\d+)?)(lld|llu|lf|ld|[dfs@])")


def unit(text):
    return {"stringUnit": {"state": "translated", "value": text}}


def placeholders(text):
    """[(序号, 完整写法)], 序号从 1 开始"""
    found = []
    for match in SPEC.finditer(text.replace("%%", "\0\0")):
        found.append((int(match[1]) if match[1] else len(found) + 1, match[2] + match[3]))
    return found


def load(table):
    with open(os.path.join(ROOT, TABLES[table]), encoding="utf-8") as file:
        return json.load(file)


def save(table, catalog):
    catalog["strings"] = dict(sorted(catalog["strings"].items()))
    with open(os.path.join(ROOT, TABLES[table]), "w", encoding="utf-8") as file:
        json.dump(catalog, file, ensure_ascii=False, indent=2)


def texts(localization):
    """一条译文里的全部写法: {单复数类别或 None: 文字}"""
    if "stringUnit" in localization:
        return {None: localization["stringUnit"]["value"]}
    return {name: form["stringUnit"]["value"] for name, form in localization["variations"]["plural"].items()}


def localization(forms):
    if None in forms:
        return unit(forms[None])
    return {"variations": {"plural": {name: unit(text) for name, text in forms.items()}}}


def fits(key, text):
    """译文里的占位必须和原文的类型对应, 不然界面一打开就会闪退"""
    wanted = dict(placeholders(key))
    return all(wanted.get(index) == kind for index, kind in placeholders(text))


# 安卓资源


def unescape(text):
    text = re.sub(r"<!\[CDATA\[(.*?)\]\]>", r"\1", text, flags=re.S)
    text = re.sub(r"</?(b|i|u|xliff:g)[^>]*>", "", text).strip()
    if len(text) > 1 and text[0] == text[-1] == '"':
        text = text[1:-1]
    text = re.sub(r"\s*\n\s*", " ", text)
    for old, new in (("\\n", "\n"), ("\\'", "'"), ('\\"', '"'), ("\\@", "@"), ("\\?", "?"), ("&lt;", "<"), ("&gt;", ">"), ("&quot;", '"'), ("&apos;", "'"), ("&amp;", "&")):
        text = text.replace(old, new)
    return re.sub(r"\\u([0-9a-fA-F]{4})", lambda match: chr(int(match[1], 16)), text)


def android(directory):
    """{名字: {单复数类别或 None: 文字}}"""
    found = {}
    for path in glob.glob(os.path.join(ROOT, "**/src/main/res", directory, "*.xml"), recursive=True):
        if os.sep + "build" + os.sep in path or "np-submodule" in path:
            continue
        with open(path, encoding="utf-8") as file:
            source = re.sub(r"<!--.*?-->", "", file.read(), flags=re.S)
        for name, text in re.findall(r'<string name="([^"]+)"[^>]*>(.*?)</string>', source, re.S):
            found[name] = {None: unescape(text)}
        for name, body in re.findall(r'<plurals name="([^"]+)"[^>]*>(.*?)</plurals>', source, re.S):
            found[name] = {quantity: unescape(text) for quantity, text in re.findall(r'<item quantity="(\w+)">(.*?)</item>', body, re.S)}
    return found


def shape(text):
    return SPEC.sub("%", text).strip().rstrip("。").replace(" ", "")


def convert(key, chinese, translated):
    """把安卓译文里的占位换成 iOS 的写法, 换不了返回 None"""
    order = [index for index, _ in placeholders(chinese)]
    kinds = placeholders(key)
    if len(order) != len(kinds):
        return None
    target = {number: kinds[position] for position, number in enumerate(order)}
    count = 0

    def replace(match):
        nonlocal count
        count += 1
        number = int(match[1]) if match[1] else count
        if number not in target:
            raise KeyError(number)
        index, kind = target[number]
        return "%" + (f"{index}$" if len(kinds) > 1 else "") + kind

    try:
        text = SPEC.sub(replace, translated)
    except KeyError:
        return None
    if not key.endswith("。"):
        text = text.rstrip("。") if not key.endswith((".", "…")) else text
        if text.endswith(".") and not text.endswith("..") and not chinese.endswith("."):
            text = text[:-1]
    return text if fits(key, text) else None


def from_android(catalog):
    chinese, english = android("values-zh"), android("values")
    names = collections.defaultdict(list)
    for name, forms in chinese.items():
        names[shape(forms.get(None) or forms.get("other", ""))].append(name)
    resources = {language: android(directory) for language, directory in LANGUAGES.items()}
    added = 0
    for key, entry in catalog["strings"].items():
        candidates = names.get(shape(key))
        if not candidates:
            continue
        own = texts(entry.get("localizations", {}).get("en", unit("")))
        own = (own.get(None) or own.get("other", "")).lower().rstrip(".")

        def said(name):
            forms = english.get(name, {})
            return SPEC.sub("%", forms.get(None) or forms.get("other", "")).lower().rstrip(".")

        exact = [name for name in candidates if said(name) == SPEC.sub("%", own)]
        # 同样的中文在安卓有几种译法, 又没有一种和这里的英文一致时, 分不清该用哪个, 留给人写
        if not exact and len({said(name) for name in candidates}) > 1:
            continue
        name = (exact or candidates)[0]
        source = chinese[name].get(None) or chinese[name]["other"]
        for language, resource in resources.items():
            if language in entry["localizations"] or name not in resource:
                continue
            forms = {quantity: convert(key, source, text) for quantity, text in resource[name].items()}
            if forms and all(forms.values()):
                entry["localizations"][language] = localization(forms)
                added += 1
    print(f"added {added}")


# 命令


def borrow(key, chinese, english):
    """安卓有同样的中文、英文又只有一种说法时直接用它"""
    names = [name for name, forms in chinese.items() if shape(forms.get(None) or forms.get("other", "")) == shape(key) and name in english]
    found = []
    for name in names:
        source = chinese[name].get(None) or chinese[name]["other"]
        forms = {quantity: convert(key, source, text) for quantity, text in english[name].items()}
        if forms and all(forms.values()) and forms not in found:
            found.append(forms)
    return found[0] if len(found) == 1 else None


def add(catalog, lines):
    added, unknown = 0, []
    chinese, english = android("values-zh"), android("values")
    for line in filter(None, (line.rstrip("\n") for line in lines)):
        key, *values = line.split("|")
        key = key.replace("\\n", "\n")
        kind = next((kind for _, kind in placeholders(key) if kind in ("lld", "d")), "lld")
        if key in catalog["strings"]:
            continue
        if not values:
            forms = borrow(key, chinese, english)
            if forms is None:
                unknown.append(line)
                continue
            catalog["strings"][key] = {"localizations": {"en": localization(forms)}}
            added += 1
            continue
        forms = {None: values[0]} if len(values) == 1 else {name: text.replace("#", f"%{kind}") for name, text in zip(("one", "other"), values)}
        broken = [text for text in forms.values() if not fits(key, text)]
        if broken:
            sys.exit(f"placeholders differ: {key} → {broken}")
        catalog["strings"][key] = {"localizations": {"en": localization(forms)}}
        added += 1
    print(f"added {added}")
    for line in unknown:
        print(line)


def missing(catalog, language, start=0, end=None):
    keys = [key for key, entry in catalog["strings"].items() if language not in entry.get("localizations", {})]
    for key in keys[int(start):int(end) if end else None]:
        english = texts(catalog["strings"][key].get("localizations", {}).get("en", unit("")))
        print(json.dumps(key, ensure_ascii=False)[1:-1] + "\t" + json.dumps(" | ".join(english.values()), ensure_ascii=False)[1:-1])


def take(catalog, language, lines):
    written, refused = 0, []
    for line in filter(None, (line.rstrip("\n") for line in lines)):
        key, *values = (json.loads(f'"{part}"') if '"' not in part.replace('\\"', "") else part for part in line.split("\t"))
        entry = catalog["strings"].get(key)
        forms = {None: values[0]} if len(values) == 1 and not re.match(r"(zero|one|two|few|many|other)=", values[0]) else dict(value.split("=", 1) for value in values)
        if entry is None or not all(text.strip() and fits(key, text) for text in forms.values()):
            refused.append(line)
            continue
        entry.setdefault("localizations", {})[language] = localization(forms)
        written += 1
    print(f"written {written}, refused {len(refused)}")
    for line in refused:
        print("  " + line)


def check(catalog):
    broken = 0
    for key, entry in catalog["strings"].items():
        for language, value in entry.get("localizations", {}).items():
            for text in texts(value).values():
                if not fits(key, text):
                    broken += 1
                    print(f"{language}: {key} → {text}")
    total = len(catalog["strings"])
    for language in ("en", *LANGUAGES):
        print(f"{language}: {sum(language in entry.get('localizations', {}) for entry in catalog['strings'].values())}/{total}")
    if broken:
        sys.exit(f"{broken} broken")


def main():
    arguments = sys.argv[1:]
    table = "app"
    if "--table" in arguments:
        position = arguments.index("--table")
        table = arguments[position + 1]
        del arguments[position:position + 2]
    if not arguments:
        sys.exit(__doc__)
    command, *rest = arguments
    catalog = load(table)
    if command == "add":
        add(catalog, sys.stdin)
    elif command == "android":
        from_android(catalog)
    elif command == "missing":
        return missing(catalog, *rest)
    elif command == "import":
        take(catalog, rest[0], sys.stdin)
    elif command == "unused":
        with open(rest[0], encoding="utf-8") as file:
            for key in file.read().splitlines():
                catalog["strings"].pop(key, None)
    elif command == "check":
        return check(catalog)
    else:
        sys.exit(__doc__)
    save(table, catalog)


if __name__ == "__main__":
    main()
