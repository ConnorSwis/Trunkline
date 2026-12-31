#!/usr/bin/env python3
"""The website, the wiki and the documentation server on this machine, in Cloudflare's own runtime (wrangler dev).

  services.py up [--no-build]      build them as scripts/deploy_sites.sh does, start all three, wait until healthy
  services.py status               address and health of each, as JSON; exit 1 unless all answer
  services.py down                 stop them
  services.py run -- COMMAND...    up, run the command with their addresses in its environment, and always down

The command gets TRUNKLINE_SITE, TRUNKLINE_WIKI and TRUNKLINE_MCP. Ports are free ones on 127.0.0.1, so worktrees do
not disturb each other. No account, no sign-in, nothing leaves the machine except npx fetching wrangler once.
Logs: reports/services/<name>.log. State: reports/services/state.json. Python standard library only.
"""
import json
import os
import pathlib
import re
import signal
import socket
import subprocess
import sys
import time
import urllib.error
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parents[1]
WORK = ROOT / "reports" / "services"
STATE = WORK / "state.json"
NAMES = ("site", "wiki", "mcp")
SECONDS = 90
HELLO = {"jsonrpc": "2.0", "id": 1, "method": "initialize", "params": {
    "protocolVersion": "2025-06-18", "capabilities": {}, "clientInfo": {"name": "health", "version": "1"}}}


def free_ports(count):
    sockets = [socket.create_server(("127.0.0.1", 0)) for _ in range(count)]
    ports = [s.getsockname()[1] for s in sockets]
    for s in sockets:
        s.close()
    return ports


def health(name, address):
    """None when the service gives its real answer, otherwise what is wrong with it."""
    request = urllib.request.Request(address)
    if name == "mcp":
        request = urllib.request.Request(address + "/mcp", json.dumps(HELLO).encode(), {
            "Content-Type": "application/json", "Accept": "application/json, text/event-stream"})
    wanted = {"site": "<title>Trunkline", "wiki": "Trunkline wiki", "mcp": '"serverInfo"'}[name]
    try:
        with urllib.request.urlopen(request, timeout=10) as answer:
            text = answer.read().decode()
    except urllib.error.HTTPError as error:
        return f"HTTP {error.code}: {error.read(300).decode(errors='replace')}"
    except OSError as error:
        return f"no answer: {error}"
    return None if wanted in text else f"answers without {wanted!r}: {text[:200]!r}"


def began(pid):
    """When the process started, or "" without one. Unlike its command line this stays the same while it starts up."""
    return subprocess.run(["ps", "-o", "lstart=", "-p", str(pid)], text=True, capture_output=True).stdout.strip()


def members(service):
    """The processes left of the service: npx can end before the runtime it started. A group keeps its number as long
    as one of it lives, so only another process with the number of the first one can make this a foreign group."""
    if service["began"] and began(service["pid"]) not in ("", service["began"]):
        return []
    return subprocess.run(["pgrep", "-g", str(service["pid"])], text=True, capture_output=True).stdout.split()


def load():
    return json.loads(STATE.read_text()) if STATE.is_file() else []


def tail(name, count=25):
    lines = (WORK / f"{name}.log").read_text(errors="replace").splitlines()
    return "\n".join(f"  {name}| {line}" for line in lines[-count:])


def down():
    for service in load():
        if not members(service):
            continue
        os.killpg(service["pid"], signal.SIGTERM)
        for _ in range(100):
            if not members(service):
                break
            time.sleep(0.1)
        else:
            os.killpg(service["pid"], signal.SIGKILL)
    STATE.unlink(missing_ok=True)


def up(build=True):
    down()
    WORK.mkdir(parents=True, exist_ok=True)
    script = ROOT / "scripts" / "deploy_sites.sh"
    if build:
        with open(WORK / "build.log", "w") as log:
            if subprocess.run([str(script), "all", "--build"], cwd=ROOT, stdout=log, stderr=log).returncode:
                raise SystemExit(f"the build failed (reports/services/build.log):\n{tail('build')}")
    version = re.search(r"^WRANGLER=(\S+)", script.read_text(), re.M).group(1)
    environment = {**os.environ, "WRANGLER_SEND_METRICS": "false", "WRANGLER_HIDE_BANNER": "true", "CI": "1"}
    services, processes = [], {}
    ports = free_ports(2 * len(NAMES))
    for name in NAMES:
        port, inspector = ports.pop(), ports.pop()
        with open(WORK / f"{name}.log", "w") as log:
            process = subprocess.Popen(
                ["npx", "--yes", f"wrangler@{version}", "dev", "--config", f"deploy/{name}/wrangler.jsonc", "--ip",
                 "127.0.0.1", "--port", str(port), "--inspector-port", str(inspector), "--show-interactive-dev-session=false"],
                cwd=ROOT, env=environment, stdin=subprocess.DEVNULL, stdout=log, stderr=log, start_new_session=True)
        processes[name] = process
        services.append({"name": name, "pid": process.pid, "began": began(process.pid),
                         "address": f"http://127.0.0.1:{port}"})
        STATE.write_text(json.dumps(services, indent=1) + "\n")
    deadline = time.time() + SECONDS
    for service in services:
        while (problem := health(service["name"], service["address"])) is not None:
            if time.time() > deadline or processes[service["name"]].poll() is not None:
                logs = tail(service["name"])
                down()
                raise SystemExit(f"{service['name']} did not become healthy: {problem}\n{logs}")
            time.sleep(0.3)
    return services


def status():
    services = [{**service, "problem": health(service["name"], service["address"])} for service in load()]
    print(json.dumps(services, indent=1))
    return 0 if services and not any(service["problem"] for service in services) else 1


def main():
    verb, *rest = sys.argv[1:] or [""]
    # A stop from outside must still reach `finally`.
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(143))
    if verb == "up":
        for service in up("--no-build" not in rest):
            print(f"{service['name']:5} {service['address']}")
        return 0
    if verb == "status":
        return status()
    if verb == "down":
        down()
        return 0
    if verb == "run" and rest[:1] == ["--"] and rest[1:]:
        try:
            addresses = {f"TRUNKLINE_{s['name'].upper()}": s["address"] for s in up()}
            return subprocess.run(rest[1:], cwd=ROOT, env={**os.environ, **addresses}).returncode
        finally:
            down()
    print(__doc__, file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main())
