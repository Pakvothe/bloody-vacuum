#!/usr/bin/env python3
"""Every test class at once, each in its own process. Build first: tools/build_relay.sh"""
import concurrent.futures
import os
import re
import subprocess
import sys
import time

HERE = os.path.dirname(os.path.abspath(__file__))


def classes():
    for name in sorted(os.listdir(HERE)):
        if name.startswith("test_") and name.endswith(".py"):
            with open(os.path.join(HERE, name)) as f:
                for found in re.findall(r"^class (\w+)\((?:unittest\.TestCase|Base)\)", f.read(), re.M):
                    if found != "Base":
                        yield f"{name[:-3]}.{found}"


def run(target):
    done = subprocess.run([sys.executable, "-m", "unittest", target], cwd=HERE, capture_output=True, text=True, timeout=120)
    count = re.search(r"Ran (\d+) test", done.stderr)
    return target, done.returncode, int(count.group(1)) if count else 0, done.stderr


def main():
    started, total, failed = time.monotonic(), 0, []
    with concurrent.futures.ThreadPoolExecutor(8) as pool:
        for target, code, count, output in pool.map(run, classes()):
            total += count
            print(f"{'ok  ' if code == 0 else 'FAIL'} {count:2} {target}")
            if code:
                failed.append(output)
    for output in failed:
        print(output)
    print(f"{total} tests, {len(failed)} classes failed, {time.monotonic() - started:.1f} s")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
