"""Show the changed pages in a comment on the pull request.

Runs after the CI of a pull request with the script of the default branch. What that CI left behind is only data: the
pull request is looked up from the run, never read from the files. The pictures are kept under refs/page-pictures/,
which neither shows up as a branch nor is downloaded by a clone.
"""

import base64
import io
import json
import os
import re
import subprocess
import sys
from urllib.parse import quote
import zipfile


ARTIFACT = "page-pictures-comment"
MARKER = "<!-- page-pictures -->"
BOT = "github-actions[bot]"
PAGE_NAME = re.compile(r"[A-Za-z0-9_-]{1,100}")
COMMIT = re.compile(r"[0-9a-f]{40}")
PNG = b"\x89PNG\r\n\x1a\n"
MOST_PAGES = 40
SHOWN_PAGES = 6
LARGEST_ARCHIVE = 60_000_000
LARGEST_FILE = 3_000_000


def github(path, method="GET", data=None):
    command = ["gh", "api", path, "--method", method]
    content = None if data is None else json.dumps(data).encode()
    if data is not None:
        command += ["--input", "-"]
    return subprocess.run(command, input=content, check=True, stdout=subprocess.PIPE, timeout=120).stdout


def read_result(content):
    """The pages with their pictures; anything that does not look like one is refused."""
    with zipfile.ZipFile(io.BytesIO(content)) as archive:
        def read(name):
            if archive.getinfo(name).file_size > LARGEST_FILE:
                raise ValueError(f"{name[:120]!r} is too large")
            return archive.read(name)

        result = json.loads(read("pages.json"))
        if not COMMIT.fullmatch(result["commit"]):
            raise ValueError("The commit is not a commit")
        pages = []
        for page in result["pages"]:
            name, kind = page["name"], page["kind"]
            if not PAGE_NAME.fullmatch(name) or kind not in ("Changed", "New", "Gone"):
                raise ValueError(f"Not a page: {str(name)[:120]!r}")
            picture = None if kind == "Gone" else read(f"{name}.png")
            if picture is not None and not picture.startswith(PNG):
                raise ValueError(f"{name} is not a PNG")
            pages.append((name, kind, picture))
    return result["commit"], bool(result["exact"]), pages


def find_pull_request(repository, environment, api):
    """The open pull request whose newest commit this run tested."""
    head = quote(f"{environment['HEAD_OWNER']}:{environment['HEAD_BRANCH']}", safe="")
    for pull in json.loads(api(f"repos/{repository}/pulls?state=open&per_page=100&head={head}")):
        if pull["head"]["sha"] == environment["HEAD_SHA"]:
            return pull["number"]
    return None


def find_comment(repository, number, api):
    page = 1
    while True:
        comments = json.loads(api(f"repos/{repository}/issues/{number}/comments?per_page=100&page={page}"))
        for comment in comments:
            if comment["user"]["login"] == BOT and comment["body"].startswith(MARKER):
                return comment["id"]
        if len(comments) < 100:
            return None
        page += 1


def store(repository, number, pictures, api):
    """Keep only the newest pictures of a pull request; a commit without parents drops the earlier ones."""
    def create(kind, data):
        return json.loads(api(f"repos/{repository}/git/{kind}", "POST", data))["sha"]

    tree = create("trees", {"tree": [
        {
            "path": f"{name}.png", "mode": "100644", "type": "blob",
            "sha": create("blobs", {"encoding": "base64", "content": base64.b64encode(picture).decode()}),
        }
        for name, picture in pictures.items()
    ]})
    commit = create("commits", {"message": f"Page pictures of #{number}", "tree": tree, "parents": []})
    ref = f"page-pictures/{number}"
    existing = json.loads(api(f"repos/{repository}/git/matching-refs/{ref}"))
    if any(found["ref"] == f"refs/{ref}" for found in existing):
        api(f"repos/{repository}/git/refs/{ref}", "PATCH", {"sha": commit, "force": True})
    else:
        api(f"repos/{repository}/git/refs", "POST", {"ref": f"refs/{ref}", "sha": commit})
    return commit


def folded(title, parts):
    return [f"<details><summary>{title}</summary>", "", *parts, "</details>", ""] if parts else []


def comment_text(base, exact, pages, picture_url, run_url):
    lines = [MARKER, "### 🖼️ 界面变化", ""]
    source = f"和改动前（{base[:9]}）相比"
    if not pages:
        return "\n".join([*lines, f"{source}，目前有图的页面都没有变化。", ""])
    shown = {
        kind: [
            f"**{name}**\n\n![{name}]({picture_url(name)})\n" for name, found, picture in pages if found == kind and picture
        ]
        for kind in ("Changed", "New")
    }
    gone = [name for name, kind, _ in pages if kind == "Gone"]
    counts = [
        f"{text} {count} 张" for text, count in
        (("变化", len(shown["Changed"])), ("新增", len(shown["New"])), ("不再有", len(gone))) if count
    ]
    lines += [f"{source}：{'，'.join(counts)}。红框是变化的地方，[完整页面在这次检查的附件里]({run_url}#artifacts)。", ""]
    if not exact:
        lines += ["> 没能画出改动前那一刻的页面，用了更早的图，有些变化可能来自别人的改动。", ""]
    lines += shown["Changed"][:SHOWN_PAGES]
    lines += folded("其余变化的页面", shown["Changed"][SHOWN_PAGES:])
    lines += folded("新增的页面", shown["New"])
    if gone:
        lines += ["不再有图的页面：" + "、".join(f"`{name}`" for name in gone), ""]
    return "\n".join(lines)


def main(environment=None, api=github):
    environment = os.environ if environment is None else environment
    repository, run = environment["GITHUB_REPOSITORY"], environment["RUN_ID"]
    listed = json.loads(api(f"repos/{repository}/actions/runs/{run}/artifacts?name={ARTIFACT}"))["artifacts"]
    artifact = next((one for one in listed if not one["expired"]), None)
    if artifact is None:
        print("This run compared no pages")
        return 0
    if artifact["size_in_bytes"] > LARGEST_ARCHIVE:
        print("The pictures are too large")
        return 1
    number = find_pull_request(repository, environment, api)
    if number is None:
        print("The pull request is closed or has newer commits")
        return 0
    base, exact, pages = read_result(api(f"repos/{repository}/actions/artifacts/{artifact['id']}/zip"))
    pages = pages[:MOST_PAGES]
    comment = find_comment(repository, number, api)
    if not pages and comment is None:
        print("No page looks different; nothing to say")
        return 0
    pictures = {name: picture for name, _, picture in pages if picture}
    commit = store(repository, number, pictures, api) if pictures else ""
    text = comment_text(
        base, exact, pages,
        lambda name: f"https://raw.githubusercontent.com/{repository}/{commit}/{name}.png",
        f"https://github.com/{repository}/actions/runs/{run}",
    )
    if comment is None:
        api(f"repos/{repository}/issues/{number}/comments", "POST", {"body": text})
    else:
        api(f"repos/{repository}/issues/comments/{comment}", "PATCH", {"body": text})
    print(f"Showed {len(pages)} pages on #{number}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
