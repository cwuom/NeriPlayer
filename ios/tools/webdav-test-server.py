#!/usr/bin/env python3
"""只在内存里存东西的 WebDAV 服务器, 给同步测试用

    python3 tools/webdav-test-server.py 18766
    NERI_WEBDAV_URL=http://127.0.0.1:18766 ./gradlew :core:jvmTest :core:macosArm64Test --tests '*LibrarySyncTest*'

账号是 neri / neri-test. 支持同步用到的条件写入、目录锁和目录列表, 目录第一次用到时自动出现
"""
import base64
import hashlib
import sys
import threading
import time
import uuid
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

AUTHORIZATION = "Basic " + base64.b64encode(b"neri:neri-test").decode()
files: dict[str, bytes] = {}
locks: dict[str, tuple[str, float]] = {}
guard = threading.RLock()


def etag(content: bytes) -> str:
    return '"' + hashlib.sha256(content).hexdigest()[:32] + '"'


def item(path: str, content: bytes | None) -> str:
    kind = "<d:resourcetype><d:collection/></d:resourcetype>" if content is None else (
        f"<d:resourcetype/><d:getetag>{etag(content)}</d:getetag><d:getcontentlength>{len(content)}</d:getcontentlength>"
        "<d:getlastmodified>Wed, 23 Dec 2026 00:00:00 GMT</d:getlastmodified>")
    return f"<d:response><d:href>{path}</d:href><d:propstat><d:prop>{kind}</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"


class Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, *_args):
        pass

    def reply(self, status: int, body: bytes = b"", **headers: str):
        self.send_response(status)
        for name, value in headers.items():
            self.send_header(name.replace("_", "-"), value)
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(body)

    def handle_request(self):
        length = int(self.headers.get("Content-Length") or 0)
        self.body = self.rfile.read(length)
        if self.headers.get("Authorization") != AUTHORIZATION:
            return self.reply(401, WWW_Authenticate='Basic realm="neri"')
        with guard:
            getattr(self, "on_" + self.command.lower())()

    do_GET = do_HEAD = do_PUT = do_DELETE = do_PROPFIND = do_LOCK = do_UNLOCK = handle_request

    def locked(self) -> bool:
        """路径在别人的目录锁里"""
        for root, (token, until) in list(locks.items()):
            if until < time.time():
                del locks[root]
            elif self.path.startswith(root) and token not in self.headers.get("If", ""):
                return True
        return False

    def precondition_failed(self) -> bool:
        current = files.get(self.path)
        wanted = self.headers.get("If-Match")
        if wanted is not None and (current is None or etag(current) != wanted):
            return True
        return self.headers.get("If-None-Match") == "*" and current is not None

    def on_get(self):
        content = files.get(self.path)
        if content is None:
            return self.reply(404)
        self.reply(200, content, ETag=etag(content))

    on_head = on_get

    def on_put(self):
        if self.locked():
            return self.reply(423)
        if self.precondition_failed():
            return self.reply(412)
        created = self.path not in files
        files[self.path] = self.body
        self.reply(201 if created else 204, ETag=etag(self.body))

    def on_delete(self):
        if self.locked():
            return self.reply(423)
        if self.precondition_failed():
            return self.reply(412)
        self.reply(204 if files.pop(self.path, None) is not None else 404)

    def on_propfind(self):
        rows = []
        if self.path in files:
            rows.append(item(self.path, files[self.path]))
        else:
            root = self.path if self.path.endswith("/") else self.path + "/"
            rows.append(item(root, None))
            if self.headers.get("Depth") != "0":
                rows += [item(path, content) for path, content in files.items() if path.startswith(root) and "/" not in path[len(root):]]
        body = f'<?xml version="1.0" encoding="utf-8"?><d:multistatus xmlns:d="DAV:">{"".join(rows)}</d:multistatus>'
        self.reply(207, body.encode(), Content_Type="application/xml; charset=utf-8")

    def on_lock(self):
        if self.locked():
            return self.reply(423)
        held = locks.get(self.path)
        token = held[0] if held else "opaquelocktoken:" + str(uuid.uuid4())
        locks[self.path] = (token, time.time() + 300)
        body = ('<?xml version="1.0" encoding="utf-8"?><d:prop xmlns:d="DAV:"><d:lockdiscovery><d:activelock>'
                "<d:locktype><d:write/></d:locktype><d:lockscope><d:exclusive/></d:lockscope><d:depth>infinity</d:depth>"
                f"<d:timeout>Second-300</d:timeout><d:locktoken><d:href>{token}</d:href></d:locktoken>"
                f"<d:lockroot><d:href>{self.path}</d:href></d:lockroot></d:activelock></d:lockdiscovery></d:prop>")
        self.reply(200, body.encode(), Content_Type="application/xml; charset=utf-8", Lock_Token=f"<{token}>")

    def on_unlock(self):
        locks.pop(self.path, None)
        self.reply(204)


if __name__ == "__main__":
    ThreadingHTTPServer(("127.0.0.1", int(sys.argv[1])), Handler).serve_forever()
