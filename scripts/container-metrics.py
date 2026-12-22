import json
import subprocess
import time
import urllib.request


def docker(*args):
    return subprocess.check_output(["docker", *args], text=True).strip()


project = docker("inspect", "-f", '{{index .Config.Labels "com.docker.compose.project"}}', "jianping-collector")
labels = ["com.docker.compose.project=" + project, "app=jianping-team"]
ids = [cid for label in labels for cid in docker("ps", "-q", "--filter", "label=" + label).split()]
containers = docker("inspect", "-f", "{{.Name}} {{.RestartCount}}", *ids)
restarts = {name.lstrip("/"): int(count) for name, count in map(str.split, containers.splitlines())}
stats = docker("stats", "--no-stream", "--format", "{{.Name}} {{.CPUPerc}} {{.MemPerc}}", *ids)
metrics = {"cpu.percent": [], "memory.percent": [], "restarts": []}
now = str(time.time_ns())
for line in stats.splitlines():
    name, cpu, memory = line.split()
    values = {"cpu.percent": float(cpu.rstrip("%")), "memory.percent": float(memory.rstrip("%")), "restarts": restarts[name]}
    for key, value in values.items():
        metrics[key].append({
            "attributes": [{"key": "container.name", "value": {"stringValue": name}}],
            "timeUnixNano": now, "asDouble": value,
        })

resource = {"attributes": [{"key": "service.name", "value": {"stringValue": "resume-infra"}}]}
gauges = [{"name": "container." + key, "gauge": {"dataPoints": points}} for key, points in metrics.items()]
body = {"resourceMetrics": [{"resource": resource, "scopeMetrics": [{"metrics": gauges}]}]}
request = urllib.request.Request("http://127.0.0.1:14318/v1/metrics", json.dumps(body).encode(),
                                 {"Content-Type": "application/json"})
with urllib.request.urlopen(request, timeout=5) as response:
    response.read()
