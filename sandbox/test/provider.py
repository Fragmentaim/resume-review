import http.server
import json
import os
from pathlib import Path
import sys
import threading
import time
import uuid


class TestProvider(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        self.send_error(405)

    def do_POST(self):
        if self.headers.get("Authorization") != "Bearer " + os.environ["TEAM_TOKEN"]:
            self.send_error(401)
            return
        b = json.loads(
            self.rfile.read(int(self.headers.get("content-length", "0"))) or "{}"
        )
        if self.path == "/v1/logs":
            for resource in b["resourceLogs"]:
                for scope in resource["scopeLogs"]:
                    for record in scope["logRecords"]:
                        attrs = {a["key"]: a["value"].get("stringValue") for a in record["attributes"]}
                        if attrs.get("event.name") == "assistant_response" and attrs.get("response") == "核对样例":
                            print("OTEL", attrs["agent"], attrs["version.id"], attrs["request_id"], flush=True)
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.end_headers()
            self.wfile.write(b"{}")
            return
        if self.path.startswith("/runtime/"):
            print("RUNTIME", self.path, b, flush=True)
            self.send_response(204)
            self.end_headers()
            return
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
        if not b.get("stream"):
            data = json.dumps(dict(id="msg_test", type="message", role="assistant",
                model=b["model"], content=[dict(type="text", text="working")],
                stop_reason="end_turn", usage=dict(input_tokens=10, output_tokens=1))).encode()
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(data)))
            self.end_headers()
            self.wfile.write(data)
            return
        for part in b["messages"][-1]["content"]:
            if isinstance(part, dict) and part.get("type") == "tool_result":
                print("RESULT", str(part.get("content"))[:300], flush=True)
        tools = [i["name"] for i in b.get("tools", []) if "name" in i]
        print("TOOLS", b.get("model"), b.get("output_config"), b.get("max_tokens"), tools, flush=True)
        designer = "/designer/" in self.path
        allowed = {"Skill", "Read", "Glob", "Grep", "mcp__resume__view_resume"}
        if designer:
            allowed.update(["Write", "Edit"])
        if any(not name.startswith("mcp__cccc__") and name not in allowed for name in tools):
            print("UNEXPECTED TOOL", tools, flush=True)
        calls = [
            part["name"]
            for msg in b["messages"]
            if msg["role"] == "assistant"
            for part in msg["content"]
            if isinstance(part, dict) and part["type"] == "tool_use"
        ]
        role = "designer" if designer else "advisor"
        path = "/work/draft/resume.html"
        steps = [
            ("Read", {"file_path": path}),
            ("Skill", {"skill": "resume-workspace"}),
            ("mcp__resume__view_resume", {}),
        ]
        if designer:
            steps.extend([
                ("Write", {"file_path": path, "content": "<p>draft</p>"}),
                ("Edit", {"file_path": path, "old_string": "draft", "new_string": "ready"}),
                ("Read", {"file_path": "/work/draft/resume.css"}),
                ("Write", {"file_path": "/work/draft/resume.css", "content": "p{color:navy}"}),
                ("Read", {"file_path": "/etc/passwd"}),
            ])
            if "只能访问" in str(b["messages"]) and "root:x:" not in str(b["messages"]):
                print("DENIED", flush=True)
        else:
            group, = (Path(sys.argv[1]).parent / "state/cccc/groups").glob("g_*")
            steps.extend([
                ("mcp__cccc__cccc_bootstrap", {"group_id": group.name}),
                ("mcp__cccc__cccc_help", {"group_id": group.name}),
                ("mcp__cccc__cccc_task", {"group_id": group.name, "action": "create", "title": "检查版式", "assignee": "designer"}),
            ])
            steps.append(("mcp__cccc__cccc_message_send", {
                "to": ["designer"],
                "text": "请检查版式",
                "insight": "页首信息过密，请核对原图中联系方式与求职意向是否应该分行。",
                "mode": "send",
            }))
        call = tools and len(calls) < len(steps)
        if call:
            name, args = steps[len(calls)]
            if name not in tools:
                print("MISSING TOOL", role, name, flush=True)
            print("STEP", role, name, flush=True)
        # Pace the synthetic stream so the PTY sees distinct model turns.
        time.sleep(0.8)
        mid = uuid.uuid4().hex[:10]
        self.send_response(200)
        self.send_header("request-id", str(uuid.uuid4()))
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
                    name=name,
                    input={},
                ),
            )
            emit(
                "content_block_delta",
                index=1,
                delta=dict(
                    type="input_json_delta",
                    partial_json=json.dumps(args),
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


class Collector(http.server.BaseHTTPRequestHandler):
    def do_POST(self):
        data = self.rfile.read(int(self.headers["Content-Length"]))
        if self.path == "/v1/traces" and b"claude_code.llm_request" in data:
            print("NATIVE_TRACE", flush=True)
        self.send_response(200)
        self.send_header("Content-Type", "application/x-protobuf")
        self.end_headers()


collector = http.server.ThreadingHTTPServer(("0.0.0.0", 4318), Collector)
threading.Thread(target=collector.serve_forever, daemon=True).start()
with http.server.ThreadingHTTPServer(("0.0.0.0", 9741), TestProvider) as s:
    s.serve_forever()
