"""Find checks that a change no longer starts for pull requests. Used by change_guard.py."""

from collections import defaultdict
from itertools import product
import re


# 删掉一项检查和放宽它一样；只看任务和脚本的名字，换行、换文件都不算删除。
# 任务带着模块路径：少查一个模块也是少查
CHECK_NAME = re.compile(
    r'(?:(?::[\w-]+)+:)?\b(?:verify[A-Z]\w+|crapReport|\w*[tT]est\w*UnitTest|testSyncIntegration|lint(?:Debug|VitalRelease)|connected\w*AndroidTest|'
    r'mutationTest|unittest discover(?: -[sp] \S+)*|(?:usb-profile|dsp-sanitizer)[ =]\w[\w-]*|(?:[a-z]+_)*(?:check|gates|boundaries|budget|score|objects|ratchets|length|tests)\.py\b)')


LEFT_OUT = re.compile(r'(?<![\w-])-x\s+\S+')
# 注释、名字、说明、触发路径、打印的文字和“文件在不在”里提到一项检查，都不等于运行它
MENTIONS = re.compile(r'^\s*(?:#|//|\*|(?:-\s*)?(?:name|description):|-\s*["\']?[^\s"\']+\.py["\']?\s*$)')
PRINTED = re.compile(r'\b(?:echo|printf)\b(?:"[^"]*"|\'[^\']*\'|[^&|;"\'])*|\s-f\s+\S+')
MATRIX_MODULE = re.compile(r'\$\{\{\s*matrix\.module\s*\}\}')
USES = re.compile(r'^\s*(?:-\s*)?uses:\s*["\']?\./([\w./-]+)', re.MULTILINE)
EVENTS = ("pull_request", "pull_request_target")
# 不写 types 时的默认值；少了 synchronize，后面再推的提交就没人检查
TYPES = {"opened", "synchronize", "reopened"}
OTHER_BRANCH = "a branch other than the default one"
# 只改这些文件时少跑几项检查很正常，不用维护者决定
UNCHECKED = re.compile(r'\.md$|^\.github/')


def checks_run(text):
    """Return the checks that a build script or workflow runs, with their module if one is given."""
    modules = re.findall(r'\bmodule:\s*["\']?(:[\w:-]+)', text or "")
    found = set()
    for line in (text or "").splitlines():
        if MENTIONS.match(line):
            continue
        # 命令写成带引号的列表时也认得出
        line = " ".join(re.sub(r'["\',()]', " ", PRINTED.sub("", line)).split())
        variants = [MATRIX_MODULE.sub(module, line) for module in modules] if MATRIX_MODULE.search(line) and modules else [line]
        for variant in variants:
            found.update(CHECK_NAME.findall(LEFT_OUT.sub("", variant)))
    return found


def matches(path, pattern):
    """The rule of crap_report.py: "*" stays in one directory, "**/" covers any number of them."""
    expression = re.escape(pattern).replace(r'\*\*/', "(?:.*/)?").replace(r'\*\*', ".*").replace(r'\*', "[^/]*")
    return re.fullmatch(expression, path) is not None


def below(lines, index):
    """Return the lines that belong to the key at index because they are indented further, or are its list."""
    indent, found = len(lines[index]) - len(lines[index].lstrip()), []
    for line in lines[index + 1:]:
        depth = len(line) - len(line.lstrip())
        if depth < indent or depth == indent and not line.lstrip().startswith("- "):
            break
        found.append(line)
    return found


def entries(lines, index):
    """Return the values of the key at index, written behind it or as a list below it."""
    value = lines[index].split(":", 1)[1] if ":" in lines[index] else ""
    values = value.strip(" []").split(",") if value.strip() else [line.strip().removeprefix("- ") for line in below(lines, index)]
    return tuple(item for item in (one.strip().strip("'\"") for one in values) if item)


def triggers(text):
    """Return one {key: values} with the filters of every pull request event that starts this workflow."""
    lines = [re.sub(r'\s+#.*', "", line) for line in text.splitlines() if line.strip() and not line.lstrip().startswith("#")]
    start = next((index for index, line in enumerate(lines) if re.match(r'["\']?on["\']?\s*:', line)), None)
    if start is None:
        return []
    found = [{} for event in entries(lines, start) if event in EVENTS]
    events = below(lines, start)
    # 只看 on 的下一层：workflow_dispatch 的输入参数也可以叫 pull_request
    depth = min((len(line) - len(line.lstrip()) for line in events), default=0)
    for index, line in enumerate(events):
        if line[:depth].isspace() and line[depth:].split(":")[0].strip("'\"") in EVENTS and ":" in line:
            filters = below(events, index)
            found.append({line.split(":")[0].strip(): entries(filters, number) for number, line in enumerate(filters)
                          if re.match(r'\s*(?:paths|branches|types)(?:-ignore)?\s*:', line)})
    return found


def accepted(name, wanted, ignored):
    """Whether a file or branch passes a filter; as on GitHub, the last pattern that matches decides."""
    if wanted:
        last = next((pattern for pattern in reversed(wanted) if matches(name, pattern.removeprefix("!"))), "!")
        return not last.startswith("!")
    return not any(matches(name, pattern) for pattern in ignored or ())


def branch_names(filters):
    """Return {(how to call it, branch name)} to try filters with, made from every pattern that one of them has."""
    found = {("master", "master"), (OTHER_BRANCH, OTHER_BRANCH)}
    for pattern in {pattern.removeprefix("!") for one in filters for pattern in (*one.get("branches", ()), *one.get("branches-ignore", ()))}:
        # 一层和两层的名字都试：把 release/** 改成 release/* 也是少查了一些分支
        found |= {(f"branches like {pattern}", pattern.replace("**", name).replace("*", "a")) for name in ("a", "a/b")} \
            if "*" in pattern else {(pattern, pattern)}
    return found


def reach(trigger, files, branches):
    """Return the changed files, target branches and events of a pull request that start a workflow with this filter."""
    return {
        "files": {path for path in files if accepted(path, trigger.get("paths"), trigger.get("paths-ignore"))},
        "branches": {(label, name) for label, name in branches
                     if accepted(name, trigger.get("branches"), trigger.get("branches-ignore"))},
        "events": set(trigger.get("types") or TYPES) & TYPES,
    }


def used_by(path, workflows):
    """Return a workflow with every reusable workflow and action below .github that it uses, also through others."""
    found, waiting = {path}, [path]
    while waiting:
        for name in USES.findall(workflows[waiting.pop()]):
            for candidate in (name, f"{name.rstrip('/')}/action.yml", f"{name.rstrip('/')}/action.yaml"):
                if candidate in workflows and candidate not in found:
                    found.add(candidate)
                    waiting.append(candidate)
    return found


def started(files):
    """Return {check: path} for what pull requests start, for all other workflows, and for scripts, and {check: triggers}.

    files holds the text of everything below .github. A script only shows that a check may still run.
    """
    workflows = {path: text for path, text in files.items() if path.startswith((".github/workflows/", ".github/actions/"))}
    checks = {path: checks_run(text) for path, text in sorted(files.items())}
    found, starting = ({}, {}, {}), defaultdict(list)
    ours = set()
    for path, text in sorted(workflows.items()):
        by_pull_requests = triggers(text) if path.startswith(".github/workflows/") else []
        for used in sorted(used_by(path, workflows)) if by_pull_requests else ():
            ours.add(used)
            for name in checks[used]:
                starting[name] += by_pull_requests
    for path, names in checks.items():
        for name in names:
            found[2 if path not in workflows else 0 if path in ours else 1].setdefault(name, path)
    return *found, starting


def covered(starting, reached):
    """Return {(branch, event): files} that start a check; one workflow only makes up for another where it runs itself."""
    found = defaultdict(set)
    for trigger in starting:
        one = reached(trigger)
        for pair in product(one["branches"], one["events"]):
            found[pair] |= one["files"]
    return found


def narrowed(before, after, reached):
    """Return [(what a pull request changes or does, decide)] that started a check before and no longer does."""
    if all(trigger in after for trigger in before):
        return []
    was, now = covered(before, reached), covered(after, reached)
    lost = {pair: files - now[pair] for pair, files in was.items()}

    def gone(position):
        """Branches or events for which nothing starts the check any more; when it is all of them, the files are to blame."""
        values = {pair[position] for pair in was}
        kept = {pair[position] for pair in was if was[pair] - lost[pair]}
        return values - kept if kept else set()

    branches, events = gone(0), gone(1)
    left = {pair: files for pair, files in lost.items() if pair[0] not in branches and pair[1] not in events}
    missing = {pair for pair, files in left.items() if any(not path.endswith(".md") for path in files)}
    found = []
    if missing:
        paths = sorted(set().union(*(left[pair] for pair in missing)), key=lambda path: (bool(UNCHECKED.search(path)), path))
        # 只在一部分分支或时机少查时要说清楚，不然看着像是别的工作流还在查
        some = sorted({label for (label, _), _ in missing}) if {pair[0] for pair in missing} != {pair[0] for pair in left} else []
        when = sorted({pair[1] for pair in missing}) if {pair[1] for pair in missing} != {pair[1] for pair in left} else []
        found.append((f"that only change files like {paths[0]} ({len(paths)} in all)"
                      f"{f' and go to {some[0]}' if some else ''}{f' after they are {in_words(when[0])}' if when else ''}", not UNCHECKED.search(paths[0])))
    found += [(f"to {label}", True) for label in sorted({label for label, _ in branches})]
    return found + [(f"after they are {in_words(event)}", True) for event in sorted(events)]


UNKNOWN = object()
EVENTS = ("pull_request", "pull_request_target")
EXPRESSION = re.compile(r"\s*(?:'((?:[^']|'')*)'|(&&|\|\||[=!<>]=|[!<>(),\[\]])|([\w.*-]+))")
TEXT_FUNCTIONS = {"contains": lambda text, part: part in text, "startswith": str.startswith, "endswith": str.endswith}


def excludes_pull_requests(condition, workflow):
    """Whether an if: of a workflow never holds for a pull request. What depends on anything but the event is not known."""
    started = [event for event in EVENTS if re.search(rf'^\s*(?:-\s*)?{event}\s*(?::|$)|^on:.*\b{event}\b', workflow, re.MULTILINE)]
    # 去掉 YAML 的注释和引号，再去掉 ${{ }}
    text = re.sub(r'\s#.*$', "", condition).strip()
    text = text[1:-1] if text[:1] == '"' == text[-1:] else text
    text = re.sub(r'^\$\{\{(.*)\}\}$', r'\1', text.strip()).strip()
    tokens = EXPRESSION.findall(text)
    if not tokens or EXPRESSION.sub("", text).strip():
        return False
    try:
        return all(truth(Condition(tokens, event).either()) is False for event in started or EVENTS[:1])
    except (IndexError, RecursionError):
        return False


def truth(value):
    return UNKNOWN if value is UNKNOWN else bool(value)


class Condition:
    """Evaluates a GitHub expression for one event, with UNKNOWN for everything else that it asks."""

    def __init__(self, tokens, event):
        self.tokens, self.event, self.at = tokens, event, 0

    def take(self, *operators):
        """Step over the next token if it is one of these operators."""
        found = self.tokens[self.at][1] if self.at < len(self.tokens) else ""
        self.at += found in operators
        return found if found in operators else ""

    def either(self):
        value = self.both()
        while self.take("||"):
            other = self.both()
            value = value if truth(value) is True else other if truth(value) is False or truth(other) is True else UNKNOWN
        return value

    def both(self):
        value = self.compared()
        while self.take("&&"):
            other = self.compared()
            value = value if truth(value) is False else other if truth(value) is True or truth(other) is False else UNKNOWN
        return value

    def compared(self):
        value = self.single()
        operator = self.take("==", "!=", "<", ">", "<=", ">=")
        if not operator:
            return value
        other = self.single()
        if UNKNOWN in (value, other) or operator not in ("==", "!="):
            return UNKNOWN
        return (value == other) == (operator == "==")

    def single(self):
        if self.take("!"):
            value = truth(self.single())
            return value if value is UNKNOWN else not value
        if self.take("("):
            value = self.either()
            self.take(")")
            return value
        text, _, word = self.tokens[self.at]
        self.at += 1
        if not word:
            # GitHub 比较文字时不分大小写
            return text.lower()
        word = word.lower()
        if self.take("("):
            return self.function(word)
        value = {"true": True, "false": False, "null": "", "github.event_name": self.event}.get(word, UNKNOWN)
        while self.take("["):
            self.either()
            self.take("]")
            value = UNKNOWN
        return float(word) if re.fullmatch(r'-?\d+(?:\.\d+)?', word) else value

    def function(self, name):
        values = []
        while not self.take(")"):
            values.append(self.either())
            self.take(",")
        known = name in TEXT_FUNCTIONS and len(values) == 2 and all(isinstance(value, str) for value in values)
        return TEXT_FUNCTIONS[name](*values) if known else UNKNOWN


def in_words(event):
    return "changed" if event == "synchronize" else event


def lost_checks(before, after, tree):
    """Return [(path, problem, decide)] for checks that the files below .github no longer start, or start less often.

    tree lists all files of the new commit; it shows which changes a filter leaves unchecked.
    """
    was, now = started(before), started(after)
    branches = branch_names([trigger for side in (was, now) for triggered in side[3].values() for trigger in triggered])
    known, compared = {}, {}

    def reached(trigger):
        # 一个工作流里有几十项检查，触发条件只算一次
        key = repr(sorted(trigger.items()))
        if key not in known:
            known[key] = reach(trigger, tree, branches)
        return known[key]

    def fewer(old, new):
        key = repr((old, new))
        if key not in compared:
            compared[key] = narrowed(old, new, reached)
        return compared[key]

    def held(name, where):
        # 不带模块的任务名会在所有模块里跑
        return where.get(name) or where.get(name.rsplit(":", 1)[-1])

    found, less = [], defaultdict(list)
    for name, path in sorted({**was[2], **was[1], **was[0]}.items()):
        if name in was[0] and held(name, now[0]):
            still = now[3].get(name, []) + now[3].get(name.rsplit(":", 1)[-1], [])
            for problem in fewer(was[3][name], still):
                less[(held(name, now[0]), problem)].append(name)
            continue
        if held(name, now[0]) or name not in was[0] and held(name, now[1]) or name not in {**was[0], **was[1]} and held(name, now[2]):
            continue
        if held(name, now[1]):
            found.append((path, f"{name} no longer runs for pull requests, only in {held(name, now[1])}", True))
        elif held(name, now[2]) and not held(name, was[2]):
            found.append((path, f"{name} is now only started by {held(name, now[2])}, if at all", False))
        else:
            found.append((path, f"{name} no longer runs", True))
    # 一个工作流里的检查一起变少，合成一条，免得刷屏
    return found + [(path, f"{', '.join(names[:3])}{f' and {len(names) - 3} more' if len(names) > 3 else ''} "
                           f"no longer {'runs' if len(names) == 1 else 'run'} for pull requests {problem}", decide)
                    for (path, (problem, decide)), names in less.items()]
