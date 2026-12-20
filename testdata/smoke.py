"""Exercise the HTTP API, including stream replay, on a running local server."""
import argparse
import json
import os
import uuid
from pathlib import Path

import requests
from inbox import read_code


def expect(response, status=200):
    if response.status_code != status:
        raise AssertionError((response.status_code, response.text[:400]))
    return response


def stream(response):
    assert response.headers["Content-Type"] == "text/event-stream"
    frames, cursor, event_id = [], 0, 0
    for line in response.iter_lines(chunk_size=1, decode_unicode=False):
        if line == b"event: preview":
            event_id = 0
        if line.startswith(b"id:"):
            event_id = int(line[3:])
        if line.startswith(b"data:"):
            event = json.loads(line[5:])
            if not event_id:
                continue
            assert event_id > cursor
            cursor = event_id
            frames.append(event)
            print(cursor, event["type"], event.get("name", event.get("stepName", "")), flush=True)
            if event["type"] == "RUN_ERROR":
                print("Run error:", event["message"], flush=True)
    return frames


def login(base, email):
    session = requests.Session()
    expect(session.post(base + "/api/auth/code", json={"email": email}), 204)
    expect(session.post(base + "/api/auth/login", json={"email": email, "code": read_code(email)}))
    assert expect(session.get(base + "/api/auth/me")).json()["email"] == email
    return session


def run(base, live, review_only=False):
    suffix = uuid.uuid4().hex[:8]
    email = f"smoke-{suffix}@example.test"
    session = login(base, email)
    source = Path(__file__).with_name("sample.pdf")
    with source.open("rb") as pdf:
        doc = expect(session.post(base + "/api/documents", files={"file": ("sample.pdf", pdf)}, data={"title": "合成简历 " + suffix}), 201).json()
    version = doc["currentVersionId"]
    assert expect(session.get(base + "/api/documents")).json()[0]["versionCount"] == 1
    assert expect(session.get(base + f"/api/versions/{version}/file?pageNo=1")).content.startswith(b"\x89PNG")
    assert requests.get(base + "/api/versions/" + version + "/file").status_code == 401
    assert expect(session.get(base + f"/api/versions/{version}/file?original=1")).content == source.read_bytes()
    stranger = login(base, f"stranger-{suffix}@example.test")
    assert stranger.put(base + f"/api/versions/{version}/selection").status_code == 404
    assert stranger.get(base + f"/api/versions/{version}/team/events").status_code == 404
    assert stranger.post(base + f"/api/versions/{version}/team/commit", json={}).status_code == 404
    assert stranger.get(base + f"/api/versions/{version}/ocr").status_code == 404
    assert stranger.post(base + f"/api/versions/{version}/ocr").status_code == 404
    assert stranger.get(base + "/api/documents/" + doc["id"]).status_code == 404
    assert stranger.get(base + "/api/versions/" + version + "/file?pageNo=1").status_code == 404
    assert stranger.get(base + "/api/admin/users").status_code == 403
    versions_url = base + f"/api/documents/{doc['id']}/versions"
    # These uploads must be rejected before the deliberately invalid file is rendered.
    invalid = {"file": ("invalid.pdf", b"not-a-pdf")}
    assert stranger.post(versions_url, files=invalid).status_code == 404
    if not live:
        other = expect(session.post(base + "/api/documents", files={"file": ("second.pdf", source.read_bytes())}), 201).json()
        wrong_parent = {"parentVersionId": other["currentVersionId"]}
        assert session.post(versions_url, data=wrong_parent, files=invalid).status_code == 404
        assert session.post(versions_url, data={"parentVersionId": version}, files=invalid).status_code == 422

    def start(kind, props, drop=False):
        run_id = str(uuid.uuid4())
        body = {"threadId": doc["id"], "runId": run_id, "state": {}, "messages": [], "tools": [], "context": [], "forwardedProps": props}
        endpoint = f"/api/{kind}/run"
        if drop:
            with expect(session.post(base + endpoint, json=body, stream=True, timeout=(10, 60))) as response:
                assert any(line.startswith(b"id:") for line in response.iter_lines(chunk_size=1))
            with expect(session.get(base + f"/api/runs/{run_id}/events?after=0", stream=True, timeout=(10, 65))) as response:
                frames = stream(response)
        else:
            with expect(session.post(base + endpoint, json=body, stream=True, timeout=(10, 65))) as response:
                frames = stream(response)
        snapshot = expect(session.get(base + f"/api/runs/{run_id}")).json()
        assert frames[0]["type"] == "RUN_STARTED"
        print(snapshot["status"], snapshot.get("scores"), "findings:", len(snapshot["findings"]), flush=True)
        assert frames[-1]["type"] == "RUN_FINISHED", snapshot.get("errorMessage")
        assert snapshot["status"] == "succeeded"
        assert stranger.get(base + f"/api/runs/{run_id}").status_code == 404
        assert len(frames) == snapshot["lastEventSeq"]
        assert stranger.get(base + f"/api/runs/{run_id}/events").status_code == 404
        if not live and kind == "reviews":
            activities = [frame["value"] for frame in frames if frame.get("name") == "resume.activity"]
            assert {"tool_started", "tool_finished", "message"} <= {entry["kind"] for entry in activities}
        if drop:
            with expect(session.get(base + f"/api/runs/{run_id}/events?after=1", stream=True)) as response:
                assert stream(response) == frames[1:]
            with expect(session.get(base + f"/api/runs/{run_id}/events?after={snapshot['lastEventSeq']}", stream=True)) as response:
                assert list(response.iter_lines()) == []
        return snapshot

    context = "后端实习 JD：必需 Go 开发经验，熟悉 PostgreSQL。加分项：做过容器化部署。"
    review = start("reviews", {"versionId": version, "reviewContext": context}, drop=True)
    assert {"layout", "content"} <= set(review["scores"])
    progress = expect(session.get(base + f"/api/versions/{version}/ocr"))
    assert progress.headers["Content-Type"] == "text/event-stream"
    pages = json.loads(progress.content.strip().removeprefix(b"data: "))
    assert pages[0]["ocrStatus"] == "succeeded" and "ocrBlocks" not in pages[0]
    expect(session.post(base + f"/api/versions/{version}/ocr"), 204)
    rename = base + f"/api/versions/{version}"
    expect(stranger.patch(rename, json={"name": "test"}), 404)
    expect(session.patch(rename, json={"name": "x" * 41}), 400)
    expect(session.patch(rename, json={"name": " 实习版 "}), 204)
    if not live:
        assert review["scores"] == {"layout": 9, "content": 9, "hasJD": True, "jobMatch": 100}
        findings = {item["agent"]: item["payload"] for item in review["findings"]}
        assert len(findings["layout"]["locations"][0]["quad"]) == 4
        assert findings["job"]["evidence"][0]["blockId"] == "P1-B02"
    if review_only:
        return
    revised = start("drafts", {"sourceReviewRunId": review["id"]})
    result = revised["resultVersionId"]
    versions = expect(session.get(base + f"/api/documents/{doc['id']}")).json()["versions"]
    assert versions[0]["id"] == result and versions[0]["parentVersionId"] == version
    assert versions[0]["versionNo"] == 2 and versions[0]["source"] == "ai"
    assert versions[1]["name"] == "实习版"
    html = expect(session.get(base + f"/api/versions/{result}/file?format=html"))
    assert b"<style>" in html.content and b"<script" not in html.content
    assert html.headers["Content-Disposition"].startswith("attachment")
    download = expect(session.get(base + f"/api/versions/{result}/file?download=1"))
    assert download.content.startswith(b"%PDF") and download.headers["Content-Disposition"].startswith("attachment")
    if os.environ.get("SMOKE_PDF_OUT"):
        Path(os.environ["SMOKE_PDF_OUT"]).write_bytes(download.content)
    followup = start("reviews", {"versionId": result, "reviewContext": context})
    if not live:
        assert followup["scores"]["layout"] == 10 and followup["scores"]["content"] == 10
    admin = login(base, os.environ.get("SMOKE_ADMIN_EMAIL", "admin@example.test"))
    expect(admin.get(base + "/api/admin/model-calls"), 404)
    actor = expect(admin.get(base + "/api/admin/users", params={"q": email})).json()["items"][0]
    expect(admin.patch(base + f"/api/admin/users/{actor['id']}/status", json={"enabled": False}), 204)
    assert session.get(base + "/api/documents").status_code == 401
    expect(admin.patch(base + f"/api/admin/users/{actor['id']}/status", json={"enabled": True}), 204)
    assert session.get(base + "/api/documents").status_code == 200
    print("HTTP verification passed", flush=True)


if __name__ == "__main__":
    args = argparse.ArgumentParser()
    args.add_argument("--base", default="http://127.0.0.1:8081")
    args.add_argument("--live", action="store_true")
    args.add_argument("--review-only", action="store_true")
    config = args.parse_args()
    run(config.base.rstrip("/"), config.live, config.review_only)
