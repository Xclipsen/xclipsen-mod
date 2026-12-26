"""Composes every clip of a video in its own process and joins them: parts.py <video.json> <shots.txt> <out.mp4>

Two to three times as fast as compose.py for the whole video. A clip whose pictures are not all there yet is waited for, so it can start while
the last ones are still drawn (bring them over with rsync).
"""
import json
import os
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from shots import pictures
from trips import Trip

BORDER = 2  # seconds of still picture around a clip, about


def main():
    video, shots, out = json.load(open(sys.argv[1], encoding="utf-8")), os.path.abspath(sys.argv[2]), sys.argv[3]
    counts = [len(pictures(Trip(clip["log"], clip["trip"], clip.get("profile", "p1")), video["fps"])) for clip in video["clips"]]
    ways, seconds = max(clip["way"] for clip in video["clips"]), sum(counts) / video["fps"] + BORDER * len(counts)
    base, runs, parts = 0, [], []
    for number, (clip, count) in enumerate(zip(video["clips"], counts)):
        part = f"{shots}.part{number}"
        os.makedirs(part + ".frames", exist_ok=True)
        for n in range(2 * count):
            link = f"{part}.frames/{n:05d}.png"
            os.path.islink(link) and os.remove(link)
            os.symlink(f"{shots}.frames/{base + n:05d}.png", link)
        base += 2 * count
        json.dump(dict(video, clips=[clip], ways=ways, seconds=seconds), open(part + ".json", "w", encoding="utf-8"), ensure_ascii=False)
        while not os.path.exists(f"{part}.frames/{2 * count - 1:05d}.png"):
            time.sleep(5)
        parts.append(part + ".mp4")
        runs.append(subprocess.Popen([sys.executable, os.path.join(os.path.dirname(os.path.abspath(__file__)), "compose.py"), part + ".json", part, parts[-1]]))
    if any([run.wait() for run in runs]):
        raise SystemExit("a part failed")
    open(shots + ".parts", "w").write("".join(f"file '{part}'\n" for part in parts))
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "concat", "-safe", "0", "-i", shots + ".parts", "-c", "copy", "-movflags", "+faststart", out], check=True)


if __name__ == "__main__":
    main()
