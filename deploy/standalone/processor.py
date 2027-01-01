"""Private desktop entry point. Only the launching process can change settings."""

import hmac
import json
import os
import sys
from threading import Thread

from waitress import serve

from reconcile_engine.ai_provider import configuration_lock
from reconcile_engine.processor import MAX_REQUEST_BYTES, application


def private_request(environ, start):
    if not hmac.compare_digest(environ.get("HTTP_AUTHORIZATION", "").encode(), authorization):
        start("403 Forbidden", [("Content-Length", "0")])
        return [b""]
    return application(environ, start)


def configure(line):
    settings = json.loads(line)
    with configuration_lock:
        os.environ["RECONCILE_V4_AI_MODE"] = settings["Mode"]
        for key, field in (("ENDPOINT", "Endpoint"), ("MODEL", "Model"), ("API_KEY", "ApiKey")):
            os.environ["RECONCILE_AI_" + key] = settings[field] if settings["Mode"] == "live" else ""


def watch_settings():
    for line in sys.stdin:
        configure(line)


if __name__ == "__main__":
    authorization = ("Bearer " + os.environ.pop("CLERKLET_PROCESSOR_KEY")).encode()
    configure(sys.stdin.readline())
    Thread(target=watch_settings, daemon=True).start()
    serve(
        private_request,
        listen="127.0.0.1:" + os.environ["CLERKLET_PROCESSOR_PORT"],
        max_request_body_size=MAX_REQUEST_BYTES,
    )
