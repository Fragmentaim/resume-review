"""Remove old local release images after a successful deployment."""
import re
import subprocess
import sys
from pathlib import Path


def docker(*args):
    return subprocess.check_output(["docker", *args], text=True).splitlines()


def candidates(current, previous):
    releases = current.parent
    repo = (current / "image").read_text().strip().split("@")[0]
    keep = [(directory / name).read_text().strip()
            for directory in (current, previous) for name in ("image", "team-image")]
    protected = set(docker("image", "inspect", "--format", "{{.Id}}", *keep))
    containers = docker("ps", "-aq")
    if containers:
        protected.update(docker("container", "inspect", "--format", "{{.Image}}", *containers))

    recorded = {path.read_text().strip() for name in ("image", "team-image")
                for path in releases.glob("*/" + name)}
    images = docker("image", "ls", "--digests", "--no-trunc", "--format",
                    "{{.Repository}} {{.Tag}} {{.Digest}} {{.ID}}")
    for row in images:
        repository, tag, digest, image_id = row.split()
        if image_id in protected:
            continue
        ref = f"{repository}:{tag}"
        if repository == repo and f"{repo}@{digest}" in recorded:
            if tag == "<none>":
                yield f"{repo}@{digest}"
            elif re.fullmatch("[0-9a-f]{40}", tag):
                yield ref
        elif re.fullmatch("resume-team:[0-9a-f]{64}", ref) and ref in recorded:
            yield ref


if __name__ == "__main__":
    for image in candidates(Path(sys.argv[1]), Path(sys.argv[2])):
        print("Removing old local image", image, flush=True)
        subprocess.run(["docker", "image", "rm", image], check=True)
