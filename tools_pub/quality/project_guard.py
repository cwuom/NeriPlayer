"""Find limits of this project that a change relaxed and that NeriGuard cannot judge, because that takes more than numbers.

These are the registers in config/quality that name shipped code (CRAP scope, dependency rules, god objects, functions
without a length limit) and the classes that mutation testing covers. NeriGuard compares everything else, see
neriguard.toml. Only reads git objects and never runs code of the compared commits. "Decide" findings fail the check,
"look" findings are only listed.
"""

import argparse
from collections import Counter
from dataclasses import dataclass
from fnmatch import fnmatchcase
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys

from change_scope import changed_files, git, merge_base
from function_length import exempted, mask, match_braces


QUALITY = "config/quality/"
GOD_OBJECTS = QUALITY + "god-objects.json"
FUNCTION_LENGTH = QUALITY + "function-length.json"
TARGET_CLASSES = re.compile(r'\btargetClasses\s*(?:\.\s*(set|add|addAll)\s*\(|\+?=)')
RULES = {
    "relaxed-setting": ("A quality limit was relaxed",
                        "Meet the old limit instead: split the code or add the missing test, then restore the setting."),
    "relaxed-build": ("Mutation testing covers less", "Restore the classes in targetClasses."),
}


@dataclass(frozen=True)
class Finding:
    rule: str
    path: str
    text: str
    decide: bool = True


class Change:
    """The files of two commits. The place of a source is its path below the source root."""

    def __init__(self, root, base, head):
        self.root, self.base, self.head = root, base, head
        self.files = changed_files(root, base, head)
        self.paths = {path for change in self.files for path in change if path}
        self.texts, self.trees, self.shipped = {}, {}, {}

    def tree(self, commit):
        if commit not in self.trees:
            names = git(self.root, "ls-tree", "-r", "--name-only", "-z", commit).split("\0")
            self.trees[commit] = dict.fromkeys(name for name in names if name)
        return self.trees[commit]

    def read(self, commit, path):
        """Return the text of a file, or None when the commit does not have it."""
        if (commit, path) not in self.texts:
            self.texts[commit, path] = git(self.root, "show", f"{commit}:{path}") if path in self.tree(commit) else None
        return self.texts[commit, path]

    def sources(self, commit):
        """Return {place: path} of the shipped files."""
        if commit not in self.shipped:
            self.shipped[commit] = {place(name): name for name in self.tree(commit) if "/src/main/" in name}
        return self.shipped[commit]

    def source_of(self, name):
        """Return the new text of the source at a place, or None."""
        return self.read(self.head, self.sources(self.head)[name]) if name in self.sources(self.head) else None

    def moved(self):
        """Return {old: new} place of the shipped files that this change renamed."""
        return {place(old): place(new) for old, new in self.files
                if old and new and old != new and "/src/main/" in old and "/src/main/" in new}

    def touched(self, name):
        return any(path.endswith("/" + name) for path in self.paths)

    def build_scripts(self, commit):
        return {name: self.read(commit, name) for name in self.tree(commit) if name.endswith(("build.gradle.kts", "build.gradle"))}

    def register(self, directory):
        """Return the parsed files of a folder in config/quality, before and after; the checks do not read its subfolders."""
        folder = QUALITY + directory
        return [[json.loads(self.read(commit, path)) for path in sorted(self.tree(commit)) if path.endswith(".json") and path.rpartition("/")[0] == folder]
                for commit in (self.base, self.head)]


def place(path):
    return path.split("/src/main/", 1)[1].split("/", 1)[-1]


def matches(path, pattern):
    """The rule of crap_report.py: "*" stays in one directory, "**/" covers any number of them."""
    expression = re.escape(pattern).replace(r'\*\*/', "(?:.*/)?").replace(r'\*\*', ".*").replace(r'\*', "[^/]*")
    return re.fullmatch(expression, path) is not None


def expression_end(masked, start, inside):
    """Return where a value ends: at the bracket that closes it, or outside of brackets with its line."""
    depth = 0
    for match in re.compile(r'[()\n]').finditer(masked, start):
        depth += {"(": 1, ")": -1}.get(match[0], 0)
        if depth < 0 or match[0] == "\n" and depth == 0 and not inside:
            return match.start()
    return len(masked)


def mutation_scope(text):
    """Return the class patterns that a build script lists for mutation testing; comments do not count."""
    masked, found = mask(text or ""), []
    for match in TARGET_CLASSES.finditer(masked):
        end = expression_end(masked, match.end(), inside=match[0].endswith("("))
        # 再写一次 set 会盖掉前面的，add 才是补充
        found = found if match[1] and match[1].startswith("add") else []
        found += [pattern.strip() for quoted in re.finditer(r'"[^"\n]*"', masked[match.end():end])
                  for pattern in text[match.end() + quoted.start() + 1:match.end() + quoted.end() - 1].split(",")]
    return found


def mutated(builds, sources):
    """Return {(source below its source root, end of a class name): build script} of everything that mutation testing covers."""
    found = {}
    for path, text in builds.items():
        patterns, root = mutation_scope(text), path.rpartition("/")[0] + "/src/main/"
        for source in sources if patterns else ():
            if source.startswith(root) and source.endswith((".kt", ".java")):
                name = source[len(root):].split("/", 1)[-1]
                dotted = name.rpartition(".")[0].replace("/", ".")
                # 文件里的类、内部类和顶层函数所在的类
                found.update({(name, end): path for end in ("", "$1", "Kt") if any(fnmatchcase(dotted + end, one) for one in patterns)})
    return found


def lost_mutations(before, after, moved):
    """Return [(path, problem, decide)] for shipped code that mutation testing covered and no longer does.

    Both sides are ({build script: text}, [every file]); moved maps the old to the new place below the source root.
    """
    (old_builds, old_files), (new_builds, new_files) = before, after
    was, now = mutated(old_builds, old_files), mutated(new_builds, new_files)
    there = {name.split("/src/main/", 1)[1].split("/", 1)[-1] for name in new_files if "/src/main/" in name}
    lost = {}
    for (name, end), path in sorted(was.items()):
        place = moved.get(name, name)
        if place in there and (place, end) not in now:
            lost.setdefault(path, {})[place] = None
    found = [(path, f"mutation testing no longer covers {', '.join(list(places)[:3])}"
                    f"{f' and {len(places) - 3} more' if len(places) > 3 else ''}", True) for path, places in lost.items()]
    # 文件名对不上的类看不出还在不在，只列出来
    names = [name.rpartition(".")[0].replace("/", ".") + end for name, end in was]
    for path, text in sorted(old_builds.items()):
        kept = mutation_scope(new_builds.get(path))
        found += [(path, f"mutation testing no longer lists {pattern}", False) for pattern in mutation_scope(text)
                  if not any(fnmatchcase(pattern, one) for one in kept) and not any(fnmatchcase(name, pattern) for name in names)]
    return found


def numbers(value, path=()):
    """Flatten nested JSON objects into {(key, ...): number}."""
    if isinstance(value, bool):
        return {}
    if isinstance(value, (int, float)):
        return {path: value}
    if isinstance(value, dict):
        merged = {}
        for key, item in value.items():
            merged.update(numbers(item, path + (key,)))
        return merged
    return {}


def raised(before, after, label):
    old, new = numbers(before), numbers(after)
    return [f"{label}: {' / '.join(key)} went from {old.get(key, 0)} to {value}"
            for key, value in sorted(new.items()) if value > old.get(key, 0)]


PROPERTY = re.compile(r'\bva[lr]\s+(?:<[^>]*>\s*)?(?:[\w<>?, *.]+\.)?(\w+)')
ACCESSOR = re.compile(r'\b(get|set)\s*\([^()]*\)\s*(?::\s*[\w<>?., ]+?\s*)?[={]')
FUNCTION = re.compile(r'\bfun\s+(?:<[^>]*>\s*)?(?:[\w<>?, *.]+\.)?(\w+)\s*\(')
# 编译器起的名字，源码里找不到
GENERATED = {"", "lambda", "default", "invoke", "invokeSuspend", "emit", "<init>", "<clinit>", "Companion", "WhenMappings"}


def visible_methods(text):
    """Return {(place, JVM name)} of the functions and written accessors of a Kotlin source, place being their class body."""
    masked = mask(text)
    pairs = sorted(match_braces(masked).items())

    def place(offset):
        return max((first for first, last in pairs if first < offset < last), default=-1)

    found = {(place(match.start()), match[1]) for match in FUNCTION.finditer(masked)}
    for match in ACCESSOR.finditer(masked):
        owner = next(reversed(list(PROPERTY.finditer(masked, 0, match.start()))), None)
        if owner:
            name = owner[1]
            already = re.match(r'is[^a-z]', name)
            found.add((place(match.start()), (name if match[1] == "get" else "set" + name[2:]) if already
                       else match[1] + name[0].upper() + name[1:]))
    return found


def in_source(name, text):
    """Whether a source still has this name; the JVM name of an accessor starts with get or set."""
    of_property = re.match(r'[gs]et([A-Z])(\w*)$', name)
    names = [name, of_property[1].lower() + of_property[2], "is" + of_property[1] + of_property[2]] if of_property else [name]
    return re.search(rf'\b(?:{"|".join(map(re.escape, names))})\b', text) is not None


def listed_methods(parts):
    return {(scope["source"], scope.get("class", ""), method) for part in parts
            for scope in part.get("method_scopes", []) for method in scope.get("methods", [])}


def every_method_listed(path, text, listed):
    """Whether single entries still name everything that can be seen in a source; nobody can tell for Java."""
    if path.endswith(".java"):
        return False
    # 两个类里的同名方法要各列一次
    seen = Counter(name for _, name in visible_methods(text))
    known = Counter(name for _, name in {(owner, method.split("$")[0]) for source, owner, method in listed if source == path})
    return bool(known) and all(known[name] >= count for name, count in seen.items())


def missing_methods(before, after, whole, source_of, touched):
    """Return [(problem, decide)] for single methods that are no longer listed although they are still there."""
    def numberless(entry):
        source, owner, method = entry
        return source, re.sub(r'\$\d+', "$", owner), re.sub(r'\$\d+', "$", method)

    def base(entry):
        return entry[0], entry[2].split("$")[0]

    old, new = listed_methods(before), listed_methods(after)
    # 编译器给协程和 lambda 编的号会变：同一处换个号不算删除
    renumbered = Counter(numberless(entry) for entry in new - old)
    kept = {base(entry) for entry in new}
    problems = []
    for entry in sorted(old - new):
        source, owner, method = entry
        text = None if whole(source) else source_of(source)
        if text is None:
            continue
        if renumbered[numberless(entry)] > 0:
            renumbered[numberless(entry)] -= 1
            continue
        names = {method.split("$")[0], *owner.rsplit(".", 1)[-1].split("$")[1:]} - GENERATED
        if touched(source) and not all(name.isdigit() or in_source(name, text) for name in names):
            continue
        # 源码没动，方法就一定还在；动过又是编译器生成的，看不出它是不是真的没了
        problems.append((f"no longer checked for CRAP: {source} {owner.rsplit('.', 1)[-1]}.{method}",
                         not touched(source) or base(entry) not in kept))
    return problems


def missing_scope(before, after, source_of, moved, sources, touched):
    """Return [(problem, decide)] for CRAP scope entries that disappeared although their source is still there.

    source_of returns the text of a source below any source root at the new commit, or None; moved maps the old to the
    new path of a source that this change renamed; sources lists all of them below their source roots; touched tells
    whether this change edits a source.
    """
    problems = []
    kept = {pattern for part in after for pattern in part.get("source_patterns", [])}
    listed = listed_methods(after)

    def whole(path):
        return any(matches(path, pattern) for pattern in kept)

    def lost(path, label):
        if whole(path):
            return []
        if not every_method_listed(path, source_of(path) or "", listed):
            return [(f"no longer checked for CRAP: {label}", True)]
        return [(f"only single methods are still checked for CRAP: {label}", False)]

    for pattern in sorted({pattern for part in before for pattern in part.get("source_patterns", [])} - kept):
        if pattern in moved:
            problems += lost(moved[pattern], f"{pattern}, now {moved[pattern]}")
        elif "*" in pattern:
            dropped = [found for path in sources() if matches(path, pattern) for found in lost(path, f"{pattern}, for example {path}")]
            problems += sorted(dropped, key=lambda found: not found[1])[:1]
        elif source_of(pattern) is not None:
            problems += lost(pattern, pattern)
    return problems + missing_methods(before, after, whole, source_of, touched)


# 差不多每条规则都放行它们
STANDARD = ("java.lang.", "java.util.", "kotlin.")


def rule_for(name, rules):
    """Return the dependency rule that covers a class; domain_dependencies.py lets no two rules cover the same one."""
    return next((rule for rule in rules if name.startswith(rule["package"]) and not excluded(name, rule)), None)


def excluded(name, rule):
    return any(name == one or name.startswith(one + "$") for one in rule.get("excluded_classes", ())) \
        or any(name.startswith(prefix) for prefix in rule.get("excluded_packages", ()))


def opened(name, old, new):
    """Return classes of which only some members, or only their use in signatures, were allowed and now everything is."""
    limited = ({*rule.get("bridges", ()), *rule.get("descriptor_only", ())} for rule in (old, new))
    was, still = limited
    return [f"dependency rules of {name} now allow all of {owner}, not only some members or signatures" for owner in sorted(was - still)
            if any(fnmatchcase(owner, pattern) for pattern in new.get("allowed_classes", ()))]


def widened(name, old, new):
    """Return what a rule allows as a whole although its earlier version, or the rule that it was split from, did not."""
    found = opened(name, old, new)
    if old["name"] != name:
        # 拆出来的规则有自己的依赖，只看有没有借机放行整个第三方库
        return found + [f"dependency rules of {name}, split from {old['name']}, allow everything in {added}"
                for added in sorted(set(new.get("allowed_classes", [])) - set(old.get("allowed_classes", [])))
                if "*" in added and not added.startswith(("moe.ouom.neriplayer.", *STANDARD))]
    for key in sorted(key for key in new if key.startswith("allowed")):
        known = set(old.get(key, []))
        # 新放行自己的一个包是正常拆分；放行整个第三方库，或者把原来的一个类换成一整包，才是放宽
        found += [f"dependency rules of {name} now allow everything in {added}" for added in sorted(set(new[key]) - known)
                  if "*" in added and (not added.startswith("moe.ouom.neriplayer.") or any(fnmatchcase(one, added) for one in known))]
    return found


def relaxed_domains(before, after, old_sources, new_sources, moved):
    """Compare which shipped classes the rules cover, so that a rule may be split, renamed or removed with its package.

    The sources are places below a source root; moved maps the old to the new place of a renamed one.
    """
    old, new = ({rule["name"]: rule for part in side for rule in part} for side in (before, after))
    origin = {place: earlier for earlier, place in moved.items()}

    def classes(source):
        # 顶层函数所在的类多一个 Kt
        dotted = source.rpartition(".")[0].replace("/", ".")
        return dotted, dotted + "Kt"

    lost, successors = {}, {(name, name) for name in set(old) & set(new)}
    for source in sorted(new_sources):
        for name, earlier in zip(classes(source), classes(origin.get(source, source))):
            rule = rule_for(earlier, old.values())
            now = rule and rule_for(name, new.values())
            if rule and not now:
                lost.setdefault(rule["name"], {})[source] = None
            elif rule and now["name"] not in old:
                successors.add((rule["name"], now["name"]))
    problems = [f"dependency rules of {name} no longer cover {', '.join(list(places)[:2])}{f' and {len(places) - 2} more' if len(places) > 2 else ''}"
                for name, places in sorted(lost.items())]
    # 按文件名对不上任何类时，看不出规则是不是还管着什么，照旧由维护者决定
    known = {name for source in {*old_sources, *new_sources} for name in classes(source)}
    problems += [f"dependency rules removed for {name}" for name in sorted(set(old) - set(new))
                 if not any(rule_for(one, [old[name]]) for one in known)]
    for name in sorted(set(old) & set(new)):
        for key in ("excluded_packages", "excluded_classes"):
            problems += [f"dependency rules of {name} no longer cover {added}" for added in sorted(set(new[name].get(key, [])) - set(old[name].get(key, [])))
                         if not any(excluded(one, {key: [added]}) for one in known)]
    return problems + [problem for earlier, name in sorted(successors) for problem in widened(name, old[earlier], new[name])]


def new_exemptions(before, after):
    """Return the functions that are free of the length limit now. A new reason, fewer functions or a narrower pattern relax nothing."""
    old, new = ([(rule["path"], name) for rule in side.get("exempt", []) for name in rule.get("functions") or ["*"]] for side in (before, after))
    # 新规则里的 * 能代表好几个字符，换成两个再比，旧规则里的 ? 就盖不住它
    return [f"new exemption from the function length limit: {path} {name}" for path, name in new if (path, name) not in old
            and not exempted(path.replace("*", "**"), name.replace("*", "**"), before.get("exempt", []))]


def registers(change):
    """Return the findings about config/quality."""
    changed, found = [path for path in change.paths if path.startswith(QUALITY) and path.endswith(".json")], []
    # 刚加进来的登记表没有旧值可比，它本身就是新的限制
    if GOD_OBJECTS in changed and change.read(change.base, GOD_OBJECTS) is not None:
        before, after = (json.loads(change.read(commit, GOD_OBJECTS) or "{}") for commit in (change.base, change.head))
        found += [Finding("relaxed-setting", GOD_OBJECTS, problem) for problem in raised(before, {key: after[key] for key in after if key in before}, "god-objects")]
        found += [Finding("relaxed-setting", GOD_OBJECTS, f"{key} is no longer limited") for key in sorted(set(before) - set(after))
                  if before[key]["path"] in change.tree(change.head)]
    if FUNCTION_LENGTH in changed and change.read(change.base, FUNCTION_LENGTH) is not None:
        found += [Finding("relaxed-setting", FUNCTION_LENGTH, problem) for problem in
                  new_exemptions(*(json.loads(change.read(commit, FUNCTION_LENGTH) or "{}") for commit in (change.base, change.head)))]
    if any(path.startswith(QUALITY + "domain-dependencies/") for path in changed):
        old, new = change.register("domain-dependencies")
        found += [Finding("relaxed-setting", QUALITY + "domain-dependencies/", problem) for problem in
                  relaxed_domains(old, new, change.sources(change.base), change.sources(change.head), change.moved())]
    if any(path.startswith(QUALITY + "crap-scope/") for path in changed):
        old, new = change.register("crap-scope")
        found += [Finding("relaxed-setting", QUALITY + "crap-scope/", problem, decide) for problem, decide in
                  missing_scope(old, new, change.source_of, change.moved(), lambda: change.sources(change.head), change.touched)]
    return found


def mutation(change):
    """Return the findings about the classes that mutation testing covers."""
    def scope(commit, path):
        return mutation_scope(change.read(commit, path)) if path else []

    if all(scope(change.base, old) == scope(change.head, new) for old, new in change.files if (old or new).endswith((".gradle.kts", ".gradle"))):
        return []
    return [Finding("relaxed-build", path, problem, decide) for path, problem, decide in lost_mutations(
        *((change.build_scripts(commit), change.tree(commit)) for commit in (change.base, change.head)), change.moved())]


def compare(root, base, head):
    change = Change(root, base, head)
    return registers(change) + mutation(change)


def plain(text):
    """One line without control characters: names and settings of a change may contain anything."""
    return " ".join(re.sub(r'[\x00-\x1f\x7f-\x9f\u2028\u2029\u202a-\u202e\u2066-\u2069]+', " ", str(text)).split())[:400]


def message(text):
    return plain(text).replace("%", "%25")


def report(findings):
    def code(text):
        # 在代码样式里，HTML、链接和 @ 都只是文字
        return "`" + plain(text).replace("`", "'") + "`"

    lines = []
    for decide, heading in ((True, "Project limits: needs the maintainer"), (False, "Project limits: worth a look")):
        chosen = [finding for finding in findings if finding.decide is decide]
        lines += [f"## {heading}", ""] if chosen else []
        for rule in dict.fromkeys(finding.rule for finding in chosen):
            title, way_out = RULES[rule]
            entries = [finding for finding in chosen if finding.rule == rule]
            lines += [f"**{title}** ({len(entries)}). {way_out}", "", *(f"- {code(one.path)} {code(one.text)}" for one in entries[:15]),
                      *([f"- … and {len(entries) - 15} more"] if len(entries) > 15 else []), ""]
    return "\n".join(lines) or "No limit of the project was relaxed: CRAP scope, dependency rules, god objects, function length exemptions, mutation testing."


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--base", default="origin/master", help="branch or commit the change goes into")
    parser.add_argument("--merge-base", help="commit to compare with, when the history between both sides is missing")
    parser.add_argument("--head", default="HEAD")
    arguments = parser.parse_args(argv)
    try:
        findings = compare(arguments.root, arguments.merge_base or merge_base(arguments.root, arguments.base, arguments.head), arguments.head)
    except (subprocess.CalledProcessError, ValueError, RecursionError) as error:
        print(f"::error title=Change guard::the comparison failed: {message(getattr(error, 'stderr', '') or error)}")
        return 2
    text, decisions = report(findings), [finding for finding in findings if finding.decide]
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with Path(os.environ["GITHUB_STEP_SUMMARY"]).open("a", encoding="utf-8") as summary:
            summary.write(text + "\n")
    if os.environ.get("GITHUB_ACTIONS"):
        # 报告里有 PR 带来的文字，打印期间让 Actions 不认任何命令；口令每次随机，PR 猜不到
        token = secrets.token_hex(16)
        print(f"::stop-commands::{token}\n{text}\n::{token}::")
        for finding in decisions[:20]:
            print(f"::error title={RULES[finding.rule][0]}::{message(finding.text)}")
    else:
        print(text)
    return 1 if decisions else 0


if __name__ == "__main__":
    sys.exit(main())
