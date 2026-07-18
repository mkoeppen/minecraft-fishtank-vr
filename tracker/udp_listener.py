#!/usr/bin/env python3
"""
Minimal UDP listener that mimics what the mod does.

Lets you verify the tracker end-to-end with no Minecraft, no JDK and no Gradle:
run this in one terminal and head_tracker.py in another. If numbers scroll here,
the wire format and the port are correct, and any later problem is on the Java side.

    python udp_listener.py
"""

import argparse
import json
import socket
import time


def main():
    parser = argparse.ArgumentParser(description="Debug listener for head-tracker packets")
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=5005)
    args = parser.parse_args()

    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.bind((args.host, args.port))

    print(f"listening on udp://{args.host}:{args.port} -- ctrl-c to stop\n")

    count = 0
    started = time.perf_counter()

    try:
        while True:
            data, _ = sock.recvfrom(512)
            count += 1

            try:
                pose = json.loads(data.decode("utf-8"))
            except (ValueError, UnicodeDecodeError):
                print(f"malformed packet: {data!r}")
                continue

            rate = count / max(time.perf_counter() - started, 1e-6)

            print(f"\rx {pose['x']:+7.1f}  y {pose['y']:+7.1f}  z {pose['z']:7.1f} cm"
                  f"   |  {count} packets  {rate:.1f} Hz", end="")
    except KeyboardInterrupt:
        print(f"\n\nstopped after {count} packets")
    finally:
        sock.close()


if __name__ == "__main__":
    main()
