#!/usr/bin/env python3
"""Sample an installed LocketX build or collect an ART profile on an API 34+ test device."""

import argparse
import json
import math
import re
import statistics
import subprocess
import sys
import tempfile
import time
from pathlib import Path


def adb(*args):
    result = subprocess.run(
        adb_command + list(args), text=True, capture_output=True, timeout=90
    )
    if result.returncode or re.search(r"^(Error|Failure|Exception):?", result.stdout, re.M):
        raise RuntimeError((result.stderr or result.stdout).strip())
    return result.stdout


def device_shell(*args):
    return adb("shell", *args)


def summarize(samples):
    if not samples:
        raise RuntimeError("The device returned no measurements.")
    return {
        "count": len(samples),
        "median_ms": round(statistics.median(samples), 3),
        "p95_ms": round(sorted(samples)[math.ceil(len(samples) * .95) - 1], 3),
    }


def cold_start(package, activity):
    device_shell("am", "force-stop", package)
    start = device_shell("am", "start", "-W", "-n", activity)
    elapsed = re.search(r"^TotalTime:\s+(\d+)", start, re.M)
    if not elapsed or int(elapsed.group(1)) <= 0:
        raise RuntimeError(f"No cold startup TotalTime was returned.\n{start.strip()}")
    return int(elapsed.group(1))


def frame_latencies(stats):
    header = None
    frames = set()
    for line in stats.splitlines():
        if line.startswith("Flags,"):
            header = line.strip(",").split(",")
        elif line.startswith("---"):
            header = None
        elif header and line and line[0].isdigit():
            values = dict(zip(header, line.strip(",").split(",")))
            if values.get("Flags") != "0":
                continue
            try:
                start = int(values["IntendedVsync"])
                end = int(values["FrameCompleted"])
            except (KeyError, ValueError):
                continue
            if 0 < start < end < 2**63 - 1:
                frames.add((start, end))
    return [(end - start) / 1_000_000 for start, end in frames]


def wait_for_operator(message):
    print(message, file=sys.stderr, flush=True)
    if not sys.stdin.readline():
        raise RuntimeError("Device interaction was cancelled.")


def memory_kib(package):
    stats = device_shell("dumpsys", "meminfo", package)
    match = re.search(r"TOTAL PSS:\s*([\d,]+)", stats) or re.search(r"^\s*TOTAL\s+([\d,]+)", stats, re.M)
    if not match:
        raise RuntimeError("No TOTAL PSS in dumpsys meminfo")
    return int(match.group(1).replace(",", ""))


def benchmark(args):
    package_info = device_shell("dumpsys", "package", args.package)
    version = re.search(r"^\s*versionName=(\S+)", package_info, re.M)
    if not version:
        raise RuntimeError(f"{args.package} is not installed on the selected device.")

    samples = []
    for _ in range(args.iterations):
        samples.append(cold_start(args.package, args.activity))
        time.sleep(1)

    report = {
        "label": args.label,
        "package": args.package,
        "version": version.group(1),
        "device_model": device_shell("getprop", "ro.product.model").strip(),
        "android_sdk": int(device_shell("getprop", "ro.build.version.sdk").strip()),
        "startup_total_time": summarize(samples),
        "startup_samples_ms": samples,
    }
    if args.memory:
        wait_for_operator("On the test account open the first Moment, wait for it to settle and press Enter. ")
        pss = [memory_kib(args.package)]
        for step in (25, 50, 75, 100):
            wait_for_operator(f"Swipe to {step} total Moments, wait for playback to settle and press Enter. ")
            pss.append(memory_kib(args.package))
        report["feed_pss_kib"] = dict(zip([0, 25, 50, 75, 100], pss))
        report["feed_pss_delta_kib"] = pss[-1] - pss[0]
        wait_for_operator("Switch accounts and return to the original account, then press Enter. ")
        report["after_account_round_trip_pss_kib"] = memory_kib(args.package)
    if args.frames:
        wait_for_operator("Put the signed-in app at the start of the journey and press Enter here. ")
        device_shell("dumpsys", "gfxinfo", args.package, "reset")
        wait_for_operator("Repeat the same swipe/tab/chat journey and press Enter here when finished. ")
        frames = frame_latencies(device_shell("dumpsys", "gfxinfo", args.package, "framestats"))
        report["frame_latency"] = summarize(frames)
    return report


def collect_profile(args):
    sdk = int(device_shell("getprop", "ro.build.version.sdk").strip())
    if sdk < 34:
        raise RuntimeError("Profile capture needs an Android 14 (API 34) or newer test device.")
    if args.output.exists():
        raise RuntimeError(f"Choose a new profile output path: {args.output}")
    wait_for_operator("Install a non-minified, profileable build on a test device. This resets its ART profile only. Press Enter to start. ")
    receiver = f"{args.package}/androidx.profileinstaller.ProfileInstallReceiver"

    def profile_broadcast(action, expected_result, *extras):
        output = device_shell("am", "broadcast", "-a", f"androidx.profileinstaller.action.{action}",
                              *extras, "-n", receiver)
        if f"Broadcast completed: result={expected_result}" not in output:
            raise RuntimeError(output.strip())

    profile_broadcast("SKIP_FILE", 10, "--es", "EXTRA_SKIP_FILE_OPERATION", "WRITE_SKIP_FILE")
    try:
        device_shell("cmd", "package", "compile", "-f", "-m", "verify", args.package)
        device_shell("pm", "art", "clear-app-profiles", args.package)
        cold_start(args.package, args.activity)
        wait_for_operator("Open Camera, swipe through the feed, visit History, Friends, a chat and Profile. Press Enter when done. ")
        time.sleep(5)
        profile_broadcast("SAVE_PROFILE", 12)
        time.sleep(1)
        device_shell("am", "force-stop", args.package)
        device_shell("pm", "dump-profiles", "--dump-classes-and-methods", args.package)
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / "profile.txt"
            adb("pull", f"/data/misc/profman/{args.package}-primary.prof.txt", str(path))
            rules = path.read_text()
        if not any(line.lstrip("HSP").startswith("Lcom/locket/app/") for line in rules.splitlines()):
            raise RuntimeError("No LocketX rules were captured. Check the build and repeat the signed-in journey.")
        with args.output.open("x", encoding="utf-8") as output:
            output.write(rules)
    finally:
        profile_broadcast("SKIP_FILE", 11, "--es", "EXTRA_SKIP_FILE_OPERATION", "DELETE_SKIP_FILE")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial", help="ADB serial when more than one device is connected")
    parser.add_argument("--package", default="com.locket.app")
    parser.add_argument("--activity", help="Fully qualified activity component")
    commands = parser.add_subparsers(dest="command", required=True)
    test = commands.add_parser("measure", help="Run on each build, on the same device and app state")
    test.add_argument("--label", required=True)
    test.add_argument("--iterations", type=int, default=10)
    test.add_argument("--memory", action="store_true", help="Measure PSS over 100 Moments and account switching")
    test.add_argument("--frames", action="store_true", help="Prompt for a manual journey and collect gfxinfo")
    profile = commands.add_parser(
        "collect-profile",
        help="Generate text rules on a dedicated API 34+ test device",
        epilog="Build with ./gradlew -PlocketXProfileCapture=true :app:assembleProfileCapture. "
        "Install that APK, then pass --package com.locket.app.profile before collect-profile.",
    )
    profile.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    if args.command == "measure" and args.iterations < 1:
        parser.error("--iterations must be positive")
    if not re.fullmatch(r"[a-zA-Z][a-zA-Z0-9_.]+", args.package):
        parser.error("invalid package name")
    args.activity = args.activity or f"{args.package}/com.locket.app.MainActivity"
    if not re.fullmatch(r"[a-zA-Z0-9_.]+/[a-zA-Z0-9_.$]+", args.activity):
        parser.error("invalid activity component")

    global adb_command
    adb_command = [args.adb] + (["-s", args.serial] if args.serial else [])
    try:
        if args.command == "measure":
            print(json.dumps(benchmark(args), indent=2, ensure_ascii=False))
        else:
            collect_profile(args)
            print(f"Saved candidate ART rules to {args.output}.")
    except (OSError, RuntimeError, subprocess.TimeoutExpired) as exc:
        parser.exit(1, f"{exc}\n")


if __name__ == "__main__":
    main()
