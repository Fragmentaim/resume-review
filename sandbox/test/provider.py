import http.server
import json
import os
import socketserver
import sys
import uuid


class TestProvider(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_error(405)

    def do_POST(self):
        b = json.loads(
            self.rfile.read(int(self.headers.get("content-length", "0"))) or "{}"
        )
        if self.path == "/changed":
            self.send_response(204)
            self.end_headers()
            return
        if "/mcp/" in self.path:
            method = b.get("method")
            print("MCP", self.path, method, flush=True)
            if "id" not in b:
                self.send_response(202)
                self.end_headers()
                return
            result = (
                {
                    "protocolVersion": b.get("params", {}).get(
                        "protocolVersion", "2025-06-18"
                    ),
                    "capabilities": {"tools": {}},
                    "serverInfo": {"name": "resume", "version": "1"},
                }
                if method == "initialize"
                else {
                    "tools": [
                        {
                            "name": "view_resume",
                            "description": "Read page",
                            "inputSchema": {"type": "object", "properties": {}},
                        }
                    ]
                }
                if method == "tools/list"
                else {"content": [{"type": "text", "text": "ok"}]}
            )
            data = json.dumps(dict(jsonrpc="2.0", id=b["id"], result=result)).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            return
        if "/messages" not in self.path or "count_tokens" in self.path:
            self.send_response(200)
            self.end_headers()
            self.wfile.write(b'{"input_tokens":200}')
            return
        tools = [i["name"] for i in b.get("tools", []) if "name" in i]
        print("TOOLS", b.get("model"), tools, flush=True)
        allowed = {
            "mcp__cccc__cccc_" + name
            for name in [
                "message_send",
                "message_reply",
                "inbox_read",
                "inbox_mark_read",
                "context_get",
                "task",
            ]
        } | {"mcp__resume__view_resume"}
        if set(tools) - allowed:
            print("UNEXPECTED TOOL", tools, flush=True)
        calls = [
            part["name"]
            for msg in b["messages"]
            if msg["role"] == "assistant"
            for part in msg["content"]
            if isinstance(part, dict) and part["type"] == "tool_use"
        ]
        call = not calls and "mcp__resume__view_resume" in tools
        send = (
            calls == ["mcp__resume__view_resume"]
            and "请查看原文" in str(b["messages"])
            and "mcp__cccc__cccc_message_send" in tools
        )
        call = call or send
        mid = uuid.uuid4().hex[:10]
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.end_headers()

        def emit(k, **v):
            self.wfile.write(
                (
                    "event: " + k + "\ndata: " + json.dumps(dict(type=k, **v)) + "\n\n"
                ).encode()
            )
            self.wfile.flush()

        emit(
            "message_start",
            message=dict(
                type="message",
                role="assistant",
                model=b["model"],
                id="msg_" + mid,
                content=[],
                stop_reason=None,
                usage=dict(input_tokens=100, output_tokens=1),
            ),
        )
        emit("content_block_start", index=0, content_block=dict(type="text", text=""))
        emit(
            "content_block_delta",
            index=0,
            delta=dict(type="text_delta", text="核对样例"),
        )
        emit("content_block_stop", index=0)
        if call:
            emit(
                "content_block_start",
                index=1,
                content_block=dict(
                    type="tool_use",
                    id="toolu_" + mid,
                    name="mcp__cccc__cccc_message_send"
                    if send
                    else "mcp__resume__view_resume",
                    input={},
                ),
            )
            emit(
                "content_block_delta",
                index=1,
                delta=dict(
                    type="input_json_delta",
                    partial_json=json.dumps(
                        {
                            "to": ["designer"],
                            "text": "请检查版式",
                            "insight": "页首信息过密，请核对原图中联系方式与求职意向是否应该分行。",
                            "mode": "send",
                        }
                        if send
                        else {}
                    ),
                ),
            )
            emit("content_block_stop", index=1)
        emit(
            "message_delta",
            delta=dict(
                stop_reason="tool_use" if call else "end_turn", stop_sequence=None
            ),
            usage=dict(output_tokens=20),
        )
        emit("message_stop")

    def address_string(self):
        return "local"


p = sys.argv[1] + "/team.sock"
if os.path.exists(p):
    os.unlink(p)
with socketserver.ThreadingUnixStreamServer(p, TestProvider) as s:
    os.chmod(p, 0o666)
    s.serve_forever()
