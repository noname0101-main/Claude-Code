#!/usr/bin/env python3
"""Minimal noverd IPC client (docs/IPC.md), used by the end-to-end tests.

  noverd-ipc.py SOCKET METHOD [PARAMS_JSON]   one request; prints the result
                                              (or the error, exit status 1)
  noverd-ipc.py SOCKET wait STATES [SECONDS]  subscribe and wait until the
                                              state is one of STATES (a,b,..);
                                              prints that State
"""
import json
import socket
import sys
import time


def main():
    path, method = sys.argv[1], sys.argv[2]
    s = socket.socket(socket.AF_UNIX)
    s.connect(path)
    f = s.makefile("rb")
    if method == "wait":
        want = sys.argv[3].split(",")
        timeout = float(sys.argv[4]) if len(sys.argv) > 4 else 30
        deadline = time.time() + timeout
        s.sendall(b'{"id":1,"method":"subscribe"}\n')
        last = None
        try:
            while time.time() < deadline:
                s.settimeout(max(0.1, deadline - time.time()))
                line = f.readline()
                if not line:
                    break
                m = json.loads(line)
                if m.get("event") == "state":
                    last = m["data"]
                    if last["state"] in want:
                        print(json.dumps(last))
                        return 0
        except (socket.timeout, TimeoutError):
            pass
        print(json.dumps(last))
        return 1
    params = json.loads(sys.argv[3]) if len(sys.argv) > 3 else {}
    s.sendall(json.dumps({"id": 1, "method": method, "params": params}).encode() + b"\n")
    s.settimeout(90)
    m = json.loads(f.readline())
    if m.get("error"):
        print(json.dumps(m["error"]))
        return 1
    print(json.dumps(m.get("result")))
    return 0


sys.exit(main())
