#!/usr/bin/env python3
"""Expose a Python vision plugin through Language Vision's versioned JSON contract."""

import argparse
import importlib.util
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

MAX_BYTES = 4 * 1024 * 1024
TASKS = {"/detect": "detect", "/action": "action"}


def load_plugin(path):
    spec = importlib.util.spec_from_file_location("language_vision_plugin", path)
    if spec is None or spec.loader is None:
        raise ValueError(f"Cannot load plugin at {path}")
    plugin = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(plugin)
    if not any(callable(getattr(plugin, task, None)) for task in TASKS.values()):
        raise ValueError("Plugin must implement detect(request) or action(request)")
    return plugin


def handler(plugin):
    class AdapterHandler(BaseHTTPRequestHandler):
        def reply(self, status, content):
            encoded = json.dumps(content, allow_nan=False).encode()
            self.send_response(status)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(encoded)))
            self.end_headers()
            self.wfile.write(encoded)

        def do_POST(self):
            task = TASKS.get(self.path)
            callback = getattr(plugin, task, None) if task else None
            if not callable(callback):
                self.reply(404, {"error": "Stage not configured"})
                return
            try:
                size = int(self.headers.get("Content-Length", 0))
                if not 0 < size <= MAX_BYTES:
                    self.reply(413, {"error": "Invalid request size"})
                    return
                request = json.loads(self.rfile.read(size))
                if (not isinstance(request, dict) or request.get("schema_version") != 1
                        or request.get("task") != task or not request.get("frames")):
                    self.reply(400, {"error": "Invalid adapter request"})
                    return
            except (ValueError, UnicodeError):
                self.reply(400, {"error": "Invalid JSON"})
                return
            try:
                result = callback(request)
                self.reply(200, {"detections" if task == "detect" else "action": result})
            except (BrokenPipeError, ConnectionResetError):
                return
            except Exception as error:
                self.log_error("%s: %s", task, error)
                self.reply(502, {"error": "Model failed"})

    return AdapterHandler


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("plugin", type=Path)
    parser.add_argument("--bind", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=8767)
    args = parser.parse_args()
    plugin = load_plugin(args.plugin)
    with ThreadingHTTPServer((args.bind, args.port), handler(plugin)) as server:
        print(f"Listening on {args.bind}:{args.port}", flush=True)
        server.serve_forever()


if __name__ == "__main__":
    main()
