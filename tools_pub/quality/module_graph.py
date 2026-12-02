"""Generate docs/architecture/module-graph.md from Gradle project dependencies and module READMEs."""

import argparse
from pathlib import Path
import re
import sys


OUTPUT = Path("docs/architecture/module-graph.md")
REGISTRY = Path("gradle/owned-modules.txt")
DEPENDENCY = re.compile(
    r'^[ \t]*(api|implementation|compileOnly|ksp)\s*\(\s*project\("(:[\w:-]+)"\)\s*\)', re.MULTILINE
)
OWNED_DEPENDENCY = re.compile(
    r'ownedLibraryPaths\s*\.\s*forEach\s*\{\s*\w+\s*->\s*implementation\s*\(\s*project\s*\(\s*\w+\s*\)\s*\)'
)
MARKDOWN_LINK = re.compile(r'\[([^\]]+)\]\([^)]*\)')
ARROWS = {"api": "==>", "implementation": "-->", "compileOnly": "-.->", "ksp": "-.->"}
LABELS = {"compileOnly": "compileOnly", "ksp": "ksp"}
COMMAND = "python3 -B tools_pub/quality/module_graph.py --write"


def node(module):
    return re.sub(r'\W', "_", module.lstrip(":"))


def module_directory(root, module):
    return root / ("app" if module == ":app" else "modules/" + module[1:].replace(":", "/"))


def responsibility(readme):
    """First paragraph of the Chinese section, or of the file when it has no language sections."""
    if not readme.is_file():
        return "缺少 README.md"
    lines = readme.read_text(encoding="utf-8").splitlines()
    for index, line in enumerate(lines):
        if line.strip() == "## 中文":
            lines = lines[index + 1:]
            break
    paragraph = []
    for line in lines:
        text = line.strip()
        if not text:
            if paragraph:
                break
            continue
        if text.startswith(("#", "[English]", "[中文]")) and not paragraph:
            continue
        paragraph.append(text)
    return MARKDOWN_LINK.sub(r'\1', " ".join(paragraph)).replace("|", "\\|") or "README.md 缺少说明段落"


def dependencies(root, modules):
    edges, depends_on_owned = [], False
    for module in modules:
        script = module_directory(root, module) / "build.gradle.kts"
        if not script.is_file():
            raise ValueError(f"{module}: missing {script.relative_to(root)}")
        text = script.read_text(encoding="utf-8")
        if module == ":app" and OWNED_DEPENDENCY.search(text):
            depends_on_owned = True
        edges.extend((module, target, kind) for kind, target in DEPENDENCY.findall(text))
    return sorted(set(edges)), depends_on_owned


def render(root):
    owned = [line.strip() for line in (root / REGISTRY).read_text(encoding="utf-8").splitlines() if line.strip()]
    edges, app_uses_owned = dependencies(root, [":app", *owned])
    support = sorted({target for _, target, _ in edges if target not in owned and target != ":app"})
    lines = [
        f"<!-- 由 tools_pub/quality/module_graph.py 生成，不要手改；更新命令：{COMMAND} -->",
        "",
        "# 模块依赖图 / Module graph",
        "",
        "依赖取自各模块 `build.gradle.kts` 的 `project(...)` 声明，测试依赖不画。"
        "粗线为 `api`，实线为 `implementation`，虚线为 `compileOnly` / `ksp`。",
    ]
    if app_uses_owned:
        lines.append("`:app` 通过 `gradle/owned-modules.txt` 依赖全部自有库，图中画成指向自有库分组的一条边。")
    lines += ["", "```mermaid", "flowchart TD", '  app[":app"]', '  subgraph owned["自有库"]']
    lines += [f'    {node(module)}["{module}"]' for module in owned]
    lines.append("  end")
    lines += [f'  {node(module)}["{module}"]' for module in support]
    if app_uses_owned:
        lines.append("  app --> owned")
    for source, target, kind in edges:
        label = f"|{LABELS[kind]}|" if kind in LABELS else ""
        lines.append(f"  {node(source)} {ARROWS[kind]}{label} {node(target)}")
    lines += ["```", "", "| 模块 | 职责（取自模块 README 第一段） |", "| --- | --- |",
              "| `:app` | " + responsibility(root / "app/README.md") + " |"]
    for module in owned:
        readme = module_directory(root, module) / "README.md"
        link = Path("../..") / readme.relative_to(root)
        lines.append(f"| [`{module}`]({link.as_posix()}) | {responsibility(readme)} |")
    if support:
        lines += ["", "非自有构建单元：" + "、".join(f"`{module}`" for module in support) + "。"]
    return "\n".join(lines) + "\n"


def check(root):
    expected = render(root)
    path = root / OUTPUT
    if not path.is_file() or path.read_text(encoding="utf-8") != expected:
        return [f"{OUTPUT} is out of date; run {COMMAND}"]
    return []


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--write", action="store_true", help="regenerate the document instead of checking it")
    args = parser.parse_args()
    try:
        if args.write:
            path = args.root / OUTPUT
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(render(args.root), encoding="utf-8")
            return 0
        errors = check(args.root)
    except (OSError, ValueError) as error:
        print(f"Module graph inputs invalid: {error}", file=sys.stderr)
        return 2
    for error in errors:
        print(error, file=sys.stderr)
    return int(bool(errors))


if __name__ == "__main__":
    sys.exit(main())
