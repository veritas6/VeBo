#!/usr/bin/env python3
"""Check one PID-filtered WeiboFixture logcat -v raw image trial."""

import argparse
import re
import sys


TRACE = re.compile(
    r"image_trial (?:phase=(client_start|server_receive) asset=(avatar|body-preview|body-original) seq=(\d+)"
    r"|phase=touch action=(down|up)|phase=feed scrolling=(true|false) target=(true|false)) ns=(\d+)"
)


def require(ok, reason):
    if not ok:
        raise ValueError(reason)


def check(lines, avatar, quality, defer):
    requests, touch, feed = [], [], []
    for line in lines:
        line = line.strip()
        if not line.startswith("image_trial "):
            continue
        event = TRACE.fullmatch(line)
        require(event is not None, "malformed image trial event")
        phase, asset, seq, action, scrolling, target, ns = event.groups()
        ns = int(ns)
        if phase:
            requests.append((int(seq), ns, phase, asset))
        elif action:
            touch.append((ns, action))
        else:
            feed.append((ns, scrolling == "true", target == "true"))

    require(touch and len(touch) % 2 == 0, "balanced timeline touch down/up is required")
    require([action for _, action in touch] == ["down", "up"] * (len(touch) // 2), "touch phases must alternate")
    times = [ns for ns, _ in touch]
    require(all(a < b for a, b in zip(times, times[1:])), "touch clock must advance")
    down, up = times[-2:]
    require(feed and feed[0][1:] == (False, False), "target must start outside the idle viewport")
    require(all(not visible for ns, _, visible in feed if ns <= down), "target was already visible")
    entering = next((ns for ns, active, visible in feed if active and visible), None)
    require(entering is not None and down < entering < up, "target must enter the viewport during the final drag")
    idle = next((ns for ns, active, visible in feed if ns > entering and not active and visible), None)
    require(idle is not None and up <= idle, "target must settle in the viewport after release")

    requests.sort()
    require([seq for seq, *_ in requests] == list(range(1, len(requests) + 1)), "request trace sequence has a gap")
    require([ns for _, ns, *_ in requests] == sorted(ns for _, ns, *_ in requests), "request clock moved backwards")
    expected = {"body-" + quality} | ({"avatar"} if avatar else set())
    require(all(ns > down for _, ns, _, _ in requests), "target request started before the measured drag")
    require({asset for *_, asset in requests} == expected, "observed assets differ from expected avatar and quality")
    for asset in expected:
        samples = [(ns, phase) for _, ns, phase, name in requests if name == asset]
        require([phase for _, phase in samples] == ["client_start", "server_receive"], f"expected one GET for {asset}")
    start = next(ns for _, ns, phase, name in requests if phase == "client_start" and name == "body-" + quality)
    if defer:
        require(start >= idle, "body request started before observed idle")
    else:
        require(down < start < idle, "body request did not start during the scroll window")
    return {"visible_during_drag_ns": entering, "release_ns": up, "idle_ns": idle, "body_start_ns": start}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--avatar", choices=("on", "off"), required=True)
    parser.add_argument("--quality", choices=("preview", "original"), required=True)
    parser.add_argument("--idle", choices=("on", "off"), required=True)
    args = parser.parse_args()
    try:
        result = check(sys.stdin, args.avatar == "on", args.quality, args.idle == "on")
    except ValueError as error:
        parser.exit(1, f"{error}\n")
    for name, value in result.items():
        print(f"{name}={value}")


if __name__ == "__main__":
    main()
