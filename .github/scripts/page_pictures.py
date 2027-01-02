"""Compare the page pictures drawn by the unit tests with those of the commit the change starts from; never fails the build.

The default branch uploads its pictures, but a push that follows soon after cancels the run, so the right ones may be
missing. Older ones would show the work of others as part of this change. When they differ, `draw_base=true` asks the
workflow to draw the pictures of the right commit, and the second call gets them with --drawn-base.
"""

import argparse
import base64
import html
import io
import json
import os
import re
from pathlib import Path
import subprocess
import sys
import zipfile


ARTIFACT = "page-pictures"
REPORT = "page-pictures-changes.html"
STYLE = """
body { font: 15px system-ui, sans-serif; margin: 24px; background: #f4f4f5; color: #18181b }
section { margin-bottom: 40px } h2 { font-size: 17px }
.row { display: flex; gap: 16px; align-items: flex-start; overflow-x: auto }
figure { margin: 0; flex: 0 0 auto } figcaption { margin-bottom: 6px; color: #52525b }
img { width: 380px; border: 1px solid #d4d4d8; display: block }
.difference { position: relative; background: #000 }
.difference img + img { position: absolute; top: 0; left: 0; mix-blend-mode: difference }
"""


def matching_artifact(artifacts, branch, base):
    """The pictures of the commit the change starts from, else of the newest run. Forks may call their branch the same."""
    usable = [
        artifact for artifact in artifacts
        if not artifact["expired"]
        and artifact["workflow_run"]["head_branch"] == branch
        and artifact["workflow_run"]["head_repository_id"] == artifact["workflow_run"]["repository_id"]
    ]
    return max(
        usable, default=None,
        key=lambda artifact: (
            artifact["workflow_run"]["head_sha"] == base, artifact["workflow_run"]["id"], artifact["created_at"]
        ),
    )


def read_folder(folder):
    return {path.stem: path.read_bytes() for path in sorted(Path(folder).glob("*.png"))}


def read_archive(content):
    with zipfile.ZipFile(io.BytesIO(content)) as archive:
        return {
            Path(name).stem: archive.read(name)
            for name in sorted(archive.namelist()) if Path(name).suffix == ".png"
        }


def differences(before, after):
    return {
        "Changed": [name for name in after if name in before and before[name] != after[name]],
        "New": [name for name in after if name not in before],
        "Gone": [name for name in before if name not in after],
    }


def image(content):
    return f'<img alt="" src="data:image/png;base64,{base64.b64encode(content).decode()}">'


def figure(caption, content, kind=""):
    return f'<figure><figcaption>{caption}</figcaption><div class="{kind}">{content}</div></figure>'


def report(found, before, after, source):
    sections = []
    for kind, names in found.items():
        for name in names:
            parts = []
            if name in before:
                parts.append(figure("Before", image(before[name])))
            if name in after:
                parts.append(figure("After", image(after[name])))
            if kind == "Changed":
                parts.append(figure("Difference (black is the same)", image(before[name]) + image(after[name]), "difference"))
            sections.append(f'<section><h2>{html.escape(name)} ({kind.lower()})</h2><div class="row">{"".join(parts)}</div></section>')
    return f"<!doctype html><meta charset=utf-8><title>Page pictures</title><style>{STYLE}</style><p>{html.escape(source)}</p>{''.join(sections)}"


def summary(found, source):
    lines = ["### Page pictures", "", source, ""]
    if not any(found.values()):
        return "\n".join([*lines, "No drawn page looks different.", ""])
    for kind, names in found.items():
        if names:
            lines += [f"- **{kind}:** " + ", ".join(f"`{name}`" for name in names)]
    return "\n".join([*lines, "", f"Open `{REPORT}` in the artifacts of this run to see them side by side.", ""])


def github(path):
    return subprocess.run(["gh", "api", path], check=True, capture_output=True, timeout=120).stdout


def download_default(repository, branch, base, api=github):
    """The pictures, the commit they show, and whether that is the one the change starts from."""
    listed = json.loads(api(f"repos/{repository}/actions/artifacts?name={ARTIFACT}&per_page=100"))["artifacts"]
    artifact = matching_artifact(listed, branch, base)
    if artifact is None:
        return None, "", False
    pictures = read_archive(api(f"repos/{repository}/actions/artifacts/{artifact['id']}/zip"))
    commit = artifact["workflow_run"]["head_sha"]
    return pictures, commit, commit == base


def drawing_tests(sources):
    """The test classes that save pages, so that only these run for the commit the change starts from."""
    found = set()
    for path in Path(sources).rglob("*Test.kt"):
        if path.stem == "PagePicturesTest":
            continue
        # A file may hold more than one class; the one above the call is the one that draws
        for match in re.finditer(r"^(?:internal )?class (\w+)|PagePictures\.save\(", path.read_text(encoding="utf-8"), re.M):
            if match[1]:
                owner = match[1]
            else:
                found.add(owner)
    return sorted(found)


def write_comment_pictures(found, before, after, commit, exact, folder):
    """What the comment on the pull request shows; page_picture_comment.py reads it in a workflow that may write."""
    from page_picture_comment import MOST_PICTURES
    from page_picture_crops import changed_page, new_page

    folder.mkdir(parents=True, exist_ok=True)
    pages, pictures = [], 0
    for kind, names in found.items():
        for name in names:
            if kind != "Gone":
                picture = changed_page(before[name], after[name]) if kind == "Changed" else new_page(after[name])
                if picture is None:
                    continue
                if pictures < MOST_PICTURES:
                    (folder / f"{name}.png").write_bytes(picture)
                    pictures += 1
            pages.append({"name": name, "kind": kind})
    (folder / "pages.json").write_text(json.dumps({"commit": commit, "exact": exact, "pages": pages}), encoding="utf-8")


def append(file, text):
    if file:
        with Path(file).open("a", encoding="utf-8") as output:
            output.write(text)


def compare(before, after, output, source, environment):
    found = differences(before, after)
    if any(found.values()):
        output.mkdir(parents=True, exist_ok=True)
        (output / REPORT).write_text(report(found, before, after, source), encoding="utf-8")
    text = summary(found, source)
    print(text)
    append(environment.get("GITHUB_STEP_SUMMARY"), text)


def main(arguments=None, environment=None, api=github):
    environment = os.environ if environment is None else environment
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--tests-in", type=Path, help="only print the names of the tests in this folder that draw pages")
    parser.add_argument("--after", type=Path)
    parser.add_argument("--drawn-base", type=Path, help="pictures drawn for the commit the change starts from")
    parser.add_argument("--output", type=Path)
    parser.add_argument("--comment", type=Path, help="folder for what the comment on the pull request shows")
    options = parser.parse_args(arguments)
    if options.tests_in:
        print("\n".join(drawing_tests(options.tests_in)))
        return 0
    if not options.after or not options.output:
        parser.error("--after and --output are needed")
    after = read_folder(options.after)
    if not after:
        print("The tests drew no page pictures; nothing to compare")
        return 0
    base, branch = environment.get("BASE_SHA", ""), environment["DEFAULT_BRANCH"]
    drawn = read_folder(options.drawn_base) if options.drawn_base else {}
    if drawn:
        before, commit, exact = drawn, base, True
    else:
        before, commit, exact = download_default(environment["GITHUB_REPOSITORY"], branch, base, api)
    if before is None:
        print("The default branch has no page pictures yet; nothing to compare")
        return 0
    # Equal to older pictures proves nothing either: the change may take back what someone else did since
    if not exact and not options.drawn_base:
        print(f"The newest pictures show {commit[:9]}, but the change starts from {base[:9]}")
        append(environment.get("GITHUB_OUTPUT"), "draw_base=true\n")
        return 0
    source = f"Compared with {branch} at {commit[:9]}."
    if not exact:
        source += f" The change starts from {base[:9]}, so a difference may come from someone else."
    compare(before, after, options.output, source, environment)
    if options.comment:
        write_comment_pictures(differences(before, after), before, after, commit, exact, options.comment)
    return 0


if __name__ == "__main__":
    sys.exit(main())
