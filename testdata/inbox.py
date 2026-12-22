"""Isolated TLS SMTP inbox for local smoke tests. Never forwards mail."""
import argparse
from email import message_from_bytes, policy
import os
import re
import signal
import ssl
import time
from pathlib import Path


def read_code(email):
    path = Path(os.environ["SMOKE_MAIL_DIR"]) / email
    for _ in range(100):
        if path.exists():
            value = path.read_text()
            if len(value) == 6:
                path.unlink()
                return value
        time.sleep(.1)
    raise TimeoutError(f"Local inbox received no code for {email}")


class Inbox:
    async def handle_DATA(self, server, session, envelope):
        address = envelope.rcpt_tos[0]
        message = message_from_bytes(envelope.original_content, policy=policy.default)
        if message["Subject"] != "简评登录验证码" or message.get_content_type() != "text/html":
            return "550 Expected HTML login email"
        html = message.get_content()
        if "5 分钟内有效" not in html or "{{code}}" in html:
            return "550 Invalid login card"
        code = re.search(r"\b\d{6}\b", html)
        if not code or not re.fullmatch(r"[a-z0-9._+-]+@example\.test", address):
            return "550 Only local test addresses accepted"
        (Path(os.environ["SMOKE_MAIL_DIR"]) / address).write_text(code.group())
        return "250 Received"


if __name__ == "__main__":
    from aiosmtpd.controller import Controller

    args = argparse.ArgumentParser()
    args.add_argument("--cert", required=True)
    args.add_argument("--key", required=True)
    args.add_argument("--port", type=int, default=14650)
    config = args.parse_args()
    Path(os.environ["SMOKE_MAIL_DIR"]).mkdir(mode=0o700, parents=True, exist_ok=True)
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.load_cert_chain(config.cert, config.key)
    smtp = Controller(Inbox(), hostname="127.0.0.1", port=config.port, ssl_context=tls,
                      auth_required=True, auth_require_tls=False,
                      auth_callback=lambda method, user, password: user == b"mail@example.test" and password == b"local-test")
    smtp.start()
    try:
        signal.pause()
    finally:
        smtp.stop()
