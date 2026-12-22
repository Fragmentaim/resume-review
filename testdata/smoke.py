"""Exercise the HTTP API, including team snapshots, on a running local server."""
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


def login(base, email):
    session = requests.Session()
    expect(session.get(base + "/api/auth/csrf"), 204)
    session.headers["X-XSRF-TOKEN"] = session.cookies["XSRF-TOKEN"]
    expect(session.post(base + "/api/auth/code", json={"email": email}), 204)
    expect(session.post(base + "/api/auth/login", json={"email": email, "code": read_code(email)}))
    assert expect(session.get(base + "/api/auth/me")).json()["email"] == email
    return session


def run(base):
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
    other = expect(session.post(base + "/api/documents", files={"file": ("second.pdf", source.read_bytes())}), 201).json()
    wrong_parent = {"parentVersionId": other["currentVersionId"]}
    assert session.post(versions_url, data=wrong_parent, files=invalid).status_code == 404
    assert session.post(versions_url, data={"parentVersionId": version}, files=invalid).status_code == 422
    with session.get(base + f"/api/versions/{version}/team/events", stream=True, timeout=15) as response:
        expect(response)
        frame = next(line for line in response.iter_lines(chunk_size=1) if line.startswith(b"data:"))
        data = json.loads(frame[5:])
        assert not data["submitted"] and not data["accepted"]
    expect(session.post(base+f"/api/versions/{version}/team/commit",json={"revision":"stale"}),409)
    expect(session.post(base+f"/api/versions/{version}/team/send",json={"role":"owner","text":"bad role"}),409)
    expect(session.post(base+"/api/reviews/run",json={}),405)
    expect(session.post(base+"/api/drafts/run",json={}),405)
    with source.open("rb") as pdf:
        child = expect(session.post(versions_url,files={"file":("v2.pdf",pdf)}),201).json()
    assert child["parentVersionId"] == version
    expect(session.put(base+f"/api/versions/{version}/selection"),204)
    assert expect(session.get(base+"/api/documents/"+doc["id"])).json()["currentVersionId"]==version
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
    run(args.parse_args().base.rstrip("/"))
