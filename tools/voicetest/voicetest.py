#!/usr/bin/env python3
"""Stage 2 voice test: how well, and how fast, is speech turned into text?

It compares three listeners on one private recording:
  cloud    Cloudflare Workers AI, whisper-large-v3-turbo, reached through the app's Worker
  laptop   faster-whisper medium.en, the model the laptop Transcription App uses
  referee  faster-whisper large-v3, used only to judge where the other two disagree

PRIVACY: the recording and every transcript stay in the work folder you name. Keep that
folder OUTSIDE this repository. This script prints numbers only, never the words.

Steps (run in this order, each one saves its result in the work folder):
  voicetest.py prep    WORK AUDIOFILE
  voicetest.py local   WORK medium.en
  voicetest.py local   WORK large-v3
  voicetest.py cloud   WORK --url https://... --key-file PATH
  voicetest.py score   WORK
"""

import argparse
import concurrent.futures
import difflib
import html
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.request
import wave
from pathlib import Path

RATE = 16000
CHUNK_MAX_S = 30.0   # longest piece sent to the cloud
CHUNK_MIN_S = 18.0   # a cut is looked for between this and CHUNK_MAX_S
FRAME_S = 0.02
PAUSE_S = 0.2


# ---------- prep ----------

def read_wav(path):
    import numpy as np
    with wave.open(str(path), "rb") as w:
        assert w.getframerate() == RATE and w.getnchannels() == 1 and w.getsampwidth() == 2
        return np.frombuffer(w.readframes(w.getnframes()), dtype=np.int16)


def write_wav(path, samples):
    with wave.open(str(path), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(RATE)
        w.writeframes(samples.tobytes())


def cut_points(samples):
    """Cut the recording into pieces of at most CHUNK_MAX_S, each cut placed in the
    quietest moment between CHUNK_MIN_S and CHUNK_MAX_S, so words are not split."""
    import numpy as np
    frame = int(RATE * FRAME_S)
    n = len(samples) // frame
    energy = np.sqrt((samples[: n * frame].astype(np.float64).reshape(n, frame) ** 2).mean(axis=1))
    win = max(1, int(PAUSE_S / FRAME_S))
    smooth = np.convolve(energy, np.ones(win) / win, mode="same")
    cuts, start = [], 0
    total = len(samples)
    while total - start > CHUNK_MAX_S * RATE:
        lo = int((start / RATE + CHUNK_MIN_S) / FRAME_S)
        hi = min(n, int((start / RATE + CHUNK_MAX_S) / FRAME_S))
        best = lo + int(np.argmin(smooth[lo:hi]))
        start = best * frame
        cuts.append(start)
    return cuts


def cmd_prep(args):
    work = Path(args.work)
    (work / "chunks").mkdir(parents=True, exist_ok=True)
    clip = work / "clip.wav"
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", args.audio, "-ac", "1", "-ar", str(RATE),
                    "-c:a", "pcm_s16le", str(clip)], check=True)
    subprocess.run(["ffmpeg", "-v", "error", "-y", "-i", str(clip), "-c:a", "flac", str(work / "clip.flac")], check=True)
    samples = read_wav(clip)
    edges = [0] + cut_points(samples) + [len(samples)]
    for old in (work / "chunks").glob("*.wav"):
        old.unlink()
    lengths = []
    for i in range(len(edges) - 1):
        piece = samples[edges[i]: edges[i + 1]]
        write_wav(work / "chunks" / f"{i:03d}.wav", piece)
        lengths.append(len(piece) / RATE)
    info = {"audio_seconds": len(samples) / RATE, "chunks": len(lengths),
            "chunk_seconds_min": min(lengths), "chunk_seconds_max": max(lengths)}
    (work / "prep.json").write_text(json.dumps(info, indent=1))
    print(json.dumps(info))


# ---------- local models ----------

def cmd_local(args):
    from faster_whisper import WhisperModel
    work = Path(args.work)
    t0 = time.time()
    model = WhisperModel(args.model, device="cpu", compute_type=args.compute_type,
                         cpu_threads=os.cpu_count() or 4, download_root=args.models)
    load_s = time.time() - t0
    t0 = time.time()
    audio = read_wav(work / "clip.wav").astype("float32") / 32768.0
    segments, _info = model.transcribe(audio, language="en", beam_size=5)
    text = " ".join(s.text.strip() for s in segments)
    run_s = time.time() - t0
    name = args.model.replace("/", "_")
    (work / f"local-{name}.txt").write_text(text)
    audio_s = json.loads((work / "prep.json").read_text())["audio_seconds"]
    timing = {"model": args.model, "compute_type": args.compute_type, "threads": os.cpu_count(),
              "load_seconds": round(load_s, 1), "transcribe_seconds": round(run_s, 1),
              "times_real_time": round(audio_s / run_s, 2), "words": len(text.split())}
    (work / f"local-{name}.json").write_text(json.dumps(timing, indent=1))
    print(json.dumps(timing))


# ---------- cloud ----------

def post_audio(url, key, path, query=""):
    data = Path(path).read_bytes()
    ctype = "audio/flac" if str(path).endswith(".flac") else "audio/wav"
    req = urllib.request.Request(url.rstrip("/") + "/transcribe" + query, data=data, method="POST",
                                 headers={"Authorization": f"Bearer {key}", "Content-Type": ctype,
                                          "User-Agent": "voicetest"})
    t0 = time.time()
    try:
        with urllib.request.urlopen(req, timeout=600) as res:
            body = json.loads(res.read())
            status = res.status
    except urllib.error.HTTPError as err:
        raw = err.read()[:400].decode("utf-8", "replace")
        try:
            body = json.loads(raw)
        except ValueError:
            body = {"error": raw}
        status = err.code
    wall = time.time() - t0
    return {"status": status, "wall_seconds": round(wall, 2), "model_ms": body.get("ms"),
            "bytes": len(data), "error": body.get("error"), "detail": body.get("detail"),
            "text": body.get("text", "")}


def cmd_cloud(args):
    work = Path(args.work)
    key = Path(args.key_file).read_text().strip()
    audio_s = json.loads((work / "prep.json").read_text())["audio_seconds"]
    query = args.query or ""
    tag = args.tag
    chunks = sorted((work / "chunks").glob("*.wav"))
    report = {"audio_seconds": audio_s, "query": query}

    def summarise(name, results, wall):
        ok = all(r["status"] == 200 for r in results)
        text = " ".join(r["text"] for r in results).strip()
        if ok:
            (work / f"cloud-{name}{tag}.txt").write_text(text)
        report[name] = {
            "ok": ok, "requests": len(results), "wall_seconds": round(wall, 2),
            "times_real_time": round(audio_s / wall, 1) if wall else None,
            "slowest_request_seconds": max(r["wall_seconds"] for r in results),
            "model_ms_total": sum(r["model_ms"] or 0 for r in results),
            "words": len(text.split()),
            "errors": [{"status": r["status"], "error": r["error"], "detail": r["detail"]}
                       for r in results if r["status"] != 200][:3],
        }
        print(name, json.dumps(report[name]))

    if "serial" in args.runs:
        t0 = time.time()
        results = [post_audio(args.url, key, c, query) for c in chunks]
        summarise("chunks-serial", results, time.time() - t0)
    if "parallel" in args.runs:
        t0 = time.time()
        with concurrent.futures.ThreadPoolExecutor(max_workers=args.parallel) as pool:
            results = list(pool.map(lambda c: post_audio(args.url, key, c, query), chunks))
        summarise("chunks-parallel", results, time.time() - t0)
    if "whole" in args.runs:
        t0 = time.time()
        results = [post_audio(args.url, key, work / "clip.flac", query)]
        summarise("whole", results, time.time() - t0)
    (work / f"cloud{tag}.json").write_text(json.dumps(report, indent=1))


# ---------- score ----------

def normaliser():
    try:
        from whisper_normalizer.english import EnglishTextNormalizer
        return EnglishTextNormalizer()
    except ImportError:
        return lambda t: re.sub(r"\s+", " ", re.sub(r"[^a-z0-9' ]+", " ", t.lower())).strip()


def differences(a, b):
    """Word-level differences between two word lists: (kind, a_words, b_words, a_index)."""
    out = []
    for kind, i1, i2, j1, j2 in difflib.SequenceMatcher(None, a, b, autojunk=False).get_opcodes():
        if kind != "equal":
            out.append((kind, a[i1:i2], b[j1:j2], i1))
    return out


def word_error_rate(ref, hyp):
    import jiwer
    m = jiwer.process_words(" ".join(ref), " ".join(hyp))
    return {"differ_percent": round(100 * m.wer, 2), "swapped": m.substitutions,
            "missing": m.deletions, "extra": m.insertions, "words": len(ref)}


def contains(words, phrase):
    n = len(phrase)
    return any(words[i:i + n] == phrase for i in range(len(words) - n + 1))


def judge(a, b, c):
    """Where a and b disagree, ask the referee c which side it agrees with.
    Returns word counts: likely mistakes by a, by b, and those nobody can settle."""
    sm = difflib.SequenceMatcher(None, a, b, autojunk=False)
    tally = {"a_wrong": 0, "b_wrong": 0, "unsettled": 0, "places": 0}
    for kind, i1, i2, j1, j2 in sm.get_opcodes():
        if kind == "equal":
            continue
        tally["places"] += 1
        before = a[max(0, i1 - 2): i1]
        after = a[i2: i2 + 2]
        a_side = contains(c, before + a[i1:i2] + after)
        b_side = contains(c, before + b[j1:j2] + after)
        size = max(i2 - i1, j2 - j1)
        if a_side and not b_side:
            tally["b_wrong"] += size
        elif b_side and not a_side:
            tally["a_wrong"] += size
        else:
            tally["unsettled"] += size
    return tally


def side_by_side(a_raw, b_raw, norm, a_name, b_name, facts):
    """An HTML page with the two transcripts in rows. Words that differ are bold and
    underlined (not colour alone)."""
    def tokens(raw):
        toks = raw.split()
        return toks, [norm(t) for t in toks]
    a_tok, a_key = tokens(a_raw)
    b_tok, b_key = tokens(b_raw)
    rows, left, right, count = [], [], [], 0
    mark = lambda ws: "<b><u>" + html.escape(" ".join(ws)) + "</u></b>" if ws else "<b>[nothing]</b>"
    for kind, i1, i2, j1, j2 in difflib.SequenceMatcher(None, a_key, b_key, autojunk=False).get_opcodes():
        if kind == "equal":
            left.append(html.escape(" ".join(a_tok[i1:i2])))
            right.append(html.escape(" ".join(b_tok[j1:j2])))
        else:
            left.append(mark(a_tok[i1:i2]))
            right.append(mark(b_tok[j1:j2]))
        count += i2 - i1
        if count >= 60 and kind == "equal":
            rows.append((" ".join(left), " ".join(right)))
            left, right, count = [], [], 0
    if left or right:
        rows.append((" ".join(left), " ".join(right)))
    body = "\n".join(f"<tr><td>{l}</td><td>{r}</td></tr>" for l, r in rows)
    facts_html = "".join(f"<li>{html.escape(f)}</li>" for f in facts)
    return f"""<!doctype html><html lang="en-AU"><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Voice test: side by side</title>
<style>
body{{font:17px/1.55 system-ui,sans-serif;margin:1.2rem;max-width:70rem;color:#1b1b1f;background:#fff}}
table{{border-collapse:collapse;width:100%;table-layout:fixed}}
th,td{{border:1px solid #9a9aa5;padding:.6rem .7rem;vertical-align:top;text-align:left}}
th{{background:#ececf2;position:sticky;top:0}}
b u{{text-decoration-thickness:2px;background:#fff3b0}}
</style>
<h1>Voice test: side by side</h1>
<p>Private. Words that differ between the two are <b><u>bold, underlined and highlighted</u></b>.
Read each marked spot and decide which side heard you right.</p>
<ul>{facts_html}</ul>
<table><thead><tr><th>{html.escape(a_name)}</th><th>{html.escape(b_name)}</th></tr></thead>
<tbody>
{body}
</tbody></table></html>"""


def cmd_score(args):
    work = Path(args.work)
    norm = normaliser()
    read = lambda name: (work / name).read_text() if (work / name).exists() else None
    raw = {"cloud": read(f"cloud-{args.cloud_run}.txt"), "laptop": read(args.laptop_file),
           "referee": read("local-large-v3.txt")}
    words = {k: norm(v).split() for k, v in raw.items() if v is not None}
    out = {"word_counts": {k: len(v) for k, v in words.items()}}
    if "cloud" in words and "laptop" in words:
        out["cloud_vs_laptop"] = word_error_rate(words["laptop"], words["cloud"])
    if "referee" in words:
        for k in ("cloud", "laptop"):
            if k in words:
                out[f"{k}_vs_referee"] = word_error_rate(words["referee"], words[k])
        if "cloud" in words and "laptop" in words:
            j = judge(words["cloud"], words["laptop"], words["referee"])
            out["referee_verdict"] = {"places_they_differ": j["places"], "cloud_likely_wrong_words": j["a_wrong"],
                                      "laptop_likely_wrong_words": j["b_wrong"], "unsettled_words": j["unsettled"]}
    (work / "score.json").write_text(json.dumps(out, indent=1))
    print(json.dumps(out, indent=1))
    if raw["cloud"] and raw["laptop"]:
        facts = [f"Words that differ: {out['cloud_vs_laptop']['differ_percent']} in every 100."]
        page = side_by_side(raw["cloud"], raw["laptop"], norm, "Cloudflare (what the app would use)",
                            "Laptop Transcription App model (medium.en)", facts)
        (work / "side-by-side.html").write_text(page)
        print("side-by-side page written to the work folder")


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = p.add_subparsers(dest="cmd", required=True)
    s = sub.add_parser("prep"); s.add_argument("work"); s.add_argument("audio"); s.set_defaults(fn=cmd_prep)
    s = sub.add_parser("local"); s.add_argument("work"); s.add_argument("model")
    s.add_argument("--compute-type", default="int8"); s.add_argument("--models", default=None)
    s.set_defaults(fn=cmd_local)
    s = sub.add_parser("cloud"); s.add_argument("work"); s.add_argument("--url", required=True)
    s.add_argument("--key-file", required=True); s.add_argument("--parallel", type=int, default=4)
    s.add_argument("--runs", default="serial,parallel,whole"); s.add_argument("--query", default="")
    s.add_argument("--tag", default=""); s.set_defaults(fn=cmd_cloud)
    s = sub.add_parser("score"); s.add_argument("work")
    s.add_argument("--cloud-run", default="chunks-serial"); s.add_argument("--laptop-file", default="local-medium.en.txt")
    s.set_defaults(fn=cmd_score)
    args = p.parse_args()
    if Path(args.work).resolve().is_relative_to(Path(__file__).resolve().parents[2]):
        sys.exit("The work folder must be outside the repository, so nothing private can be committed.")
    args.fn(args)


if __name__ == "__main__":
    main()
