#!/usr/bin/env python3
"""A TCP forwarder on 127.0.0.1 which counts the real bytes between clients and a server, per connection and
direction. It can also slow each direction to a byte rate and add latency, for the constrained-link case.

Usage: netproxy.py --listen PORT --target PORT --out FILE [--rate BYTES_PER_SECOND] [--latency-ms N]
Runs until killed; FILE is rewritten once a second. Both ends are loopback; nothing else can connect.
"""
import argparse
import json
import pathlib
import queue
import socket
import threading
import time

HOST = "127.0.0.1"


class Proxy:
    def __init__(self, listen, target, rate=0, latency_ms=0):
        self.target, self.rate, self.latency = target, rate, latency_ms / 1000
        self.connections = []  # {"toServer": bytes, "toClient": bytes, "open": bool}
        self.lock = threading.Lock()
        self.server = socket.socket()
        self.server.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.server.bind((HOST, listen))
        self.server.listen(8)
        self.port = self.server.getsockname()[1]

    def serve(self):
        while True:
            try:
                client, _ = self.server.accept()
            except OSError:
                return  # closed
            try:
                upstream = socket.create_connection((HOST, self.target), timeout=10)
            except OSError:
                client.close()
                continue
            upstream.settimeout(None)
            with self.lock:
                counts = {"toServer": 0, "toClient": 0, "open": True, "since": int(time.time() * 1000)}
                self.connections.append(counts)
            self.pipe(client, upstream, counts, "toServer")
            self.pipe(upstream, client, counts, "toClient")

    def pipe(self, source, target, counts, key):
        """One thread reads and counts, one writes after the latency and at the rate. The queue is bounded, so a
        slow link pushes back on the sender as a real one does."""
        waiting = queue.Queue(64)

        def read():
            try:
                while True:
                    data = source.recv(65536)
                    if not data:
                        break
                    with self.lock:
                        counts[key] += len(data)
                    waiting.put((time.monotonic() + self.latency, data))
            except OSError:
                pass
            waiting.put((0, None))

        def write():
            free_at = 0.0
            failed = False
            while True:
                due, data = waiting.get()
                if data is None:
                    break
                if failed:
                    continue  # drain, so that the reader never blocks on a full queue
                start = max(time.monotonic(), due, free_at)
                time.sleep(max(0.0, start - time.monotonic()))
                if self.rate:
                    free_at = start + len(data) / self.rate
                try:
                    target.sendall(data)
                except OSError:
                    failed = True
            with self.lock:
                counts["open"] = False
            try:
                target.shutdown(socket.SHUT_WR)
            except OSError:
                pass

        for work in (read, write):
            threading.Thread(target=work, daemon=True).start()

    def totals(self):
        with self.lock:
            connections = [dict(c) for c in self.connections]
        return {"toServer": sum(c["toServer"] for c in connections),
                "toClient": sum(c["toClient"] for c in connections), "connections": connections}

    def start(self):
        threading.Thread(target=self.serve, daemon=True).start()
        return self

    def close(self):
        self.server.close()


def main():
    parser = argparse.ArgumentParser(description=__doc__.split("\n")[0])
    parser.add_argument("--listen", type=int, required=True)
    parser.add_argument("--target", type=int, required=True)
    parser.add_argument("--out", type=pathlib.Path, required=True)
    parser.add_argument("--rate", type=int, default=0)
    parser.add_argument("--latency-ms", type=int, default=0)
    arguments = parser.parse_args()
    proxy = Proxy(arguments.listen, arguments.target, arguments.rate, arguments.latency_ms).start()
    print(f"forwarding 127.0.0.1:{proxy.port} to 127.0.0.1:{arguments.target}", flush=True)
    while True:
        time.sleep(1)
        temporary = arguments.out.with_suffix(".tmp")
        temporary.write_text(json.dumps(proxy.totals()) + "\n")
        temporary.replace(arguments.out)


if __name__ == "__main__":
    main()
