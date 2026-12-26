"""Compare the page pictures drawn by the unit tests with the latest ones from the default branch; never fails the build."""

import argparse
import base64
import html
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import zipfile


ARTIFACT = "page-pictures"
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


def report(found, before, after):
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
    return f"<!doctype html><meta charset=utf-8><title>Page pictures</title><style>{STYLE}</style>{''.join(sections)}"


def summary(found, source):
    lines = ["### Page pictures", "", f"Compared with {source}.", ""]
    if not any(found.values()):
        return "\n".join([*lines, "No drawn page looks different.", ""])
    for kind, names in found.items():
        if names:
            lines += [f"- **{kind}:** " + ", ".join(f"`{name}`" for name in names)]
    return "\n".join([*lines, "", "Open `page-pictures-changes` in the artifacts of this run to see them side by side.", ""])


def github(path):
    return subprocess.run(["gh", "api", path], check=True, capture_output=True, timeout=120).stdout


def download_default(repository, branch, base, api=github):
    listed = json.loads(api(f"repos/{repository}/actions/artifacts?name={ARTIFACT}&per_page=100"))["artifacts"]
    artifact = matching_artifact(listed, branch, base)
    if artifact is None:
        return None, ""
    pictures = read_archive(api(f"repos/{repository}/actions/artifacts/{artifact['id']}/zip"))
    return pictures, f"`{branch}` at `{artifact['workflow_run']['head_sha'][:9]}`"


def compare(before, after, output, source):
    found = differences(before, after)
    if any(found.values()):
        output.mkdir(parents=True, exist_ok=True)
        (output / "index.html").write_text(report(found, before, after), encoding="utf-8")
    return summary(found, source)


def main(arguments=None, environment=None, api=github):
    environment = os.environ if environment is None else environment
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--after", type=Path, required=True)
    parser.add_argument("--before", type=Path, help="compare with this folder instead of downloading")
    parser.add_argument("--output", type=Path, required=True)
    options = parser.parse_args(arguments)
    after = read_folder(options.after)
    if not after:
        print("The tests drew no page pictures; nothing to compare")
        return 0
    if options.before:
        before, source = read_folder(options.before), f"`{options.before}`"
    else:
        before, source = download_default(
            environment["GITHUB_REPOSITORY"], environment["DEFAULT_BRANCH"], environment.get("BASE_SHA", ""), api
        )
    if before is None:
        print("The default branch has no page pictures yet; nothing to compare")
        return 0
    text = compare(before, after, options.output, source)
    print(text)
    if environment.get("GITHUB_STEP_SUMMARY"):
        with Path(environment["GITHUB_STEP_SUMMARY"]).open("a", encoding="utf-8") as file:
            file.write(text)
    return 0


if __name__ == "__main__":
    sys.exit(main())
