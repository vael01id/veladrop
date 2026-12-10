#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
#
# Vela Celestial Tactile SFX Generator
# Copyright (C) 2026 Vela Contributors
#
# This program is free software: you can redistribute it and/or modify
# it under the terms of the GNU General Public License as published by
# the Free Software Foundation, either version 3 of the License, or
# (at your option) any later version.
#
# 100% original procedural physical-acoustic DSP synthesis for Vela's 5 UI cues.
# Outputs identical 44.1 kHz stereo 16-bit PCM WAV files for Desktop and Android:
# smooth bowed frosted-crystal harmonics + silky matte air breath, zero sharp pops
# and zero pitch-bend artifacts.

from __future__ import annotations

import array
import hashlib
import math
import os
import random
import struct
import wave
from pathlib import Path
from typing import Callable

SAMPLE_RATE = 44_100
CHANNELS = 2
SAMPLE_WIDTH = 2
MAX_TOTAL_BYTES = 280 * 1024
TWO_PI = 2.0 * math.pi


class Svf:
    """Zero-delay feedback state-variable filter stable under smooth modulation."""

    def __init__(self, sr: int = SAMPLE_RATE) -> None:
        self.sr = float(sr)
        self.ic1 = 0.0
        self.ic2 = 0.0

    def step(self, x: float, fc: float, q: float) -> tuple[float, float, float]:
        fc_c = max(30.0, min(fc, 0.44 * self.sr))
        k = 1.0 / max(0.5, q)
        g = math.tan(math.pi * fc_c / self.sr)
        a1 = 1.0 / (1.0 + g * (g + k))
        a2 = g * a1
        a3 = g * a2
        v3 = x - self.ic2
        v1 = a1 * self.ic1 + a2 * v3
        v2 = self.ic2 + a2 * self.ic1 + a3 * v3
        self.ic1 = 2.0 * v1 - self.ic1
        self.ic2 = 2.0 * v2 - self.ic2
        return v2, k * v1, x - k * v1 - v2


def velvet_room(
    left: list[float],
    right: list[float],
    wet: float = 0.22,
    fb: float = 0.42,
    damp: float = 4200.0,
) -> tuple[list[float], list[float]]:
    n = len(left)
    alpha = 1.0 - math.exp(-TWO_PI * damp / SAMPLE_RATE)

    def comb(inp: list[float], delays_ms: list[float]) -> list[float]:
        acc = [0.0] * n
        sc = 1.0 / len(delays_ms)
        for dm in delays_ms:
            d = max(1, int(round(dm * SAMPLE_RATE / 1000.0)))
            buf = [0.0] * d
            lp = 0.0
            idx = 0
            for i in range(n):
                y = buf[idx]
                lp += alpha * (y - lp)
                buf[idx] = inp[i] + lp * fb
                acc[i] += y * sc
                idx = 0 if idx + 1 == d else idx + 1
        return acc

    wl = comb(left, [11.3, 17.9, 25.1, 33.7])
    wr = comb(right, [12.7, 19.3, 26.9, 35.3])
    return (
        [left[i] + (0.78 * wl[i] + 0.22 * wr[i]) * wet for i in range(n)],
        [right[i] + (0.78 * wr[i] + 0.22 * wl[i]) * wet for i in range(n)],
    )


def add_bowed_crystal(
    left: list[float],
    right: list[float],
    start_s: float,
    dur_s: float,
    freq_hz: float,
    amp: float,
    pan: float = 0.0,
    attack_s: float = 0.040,
    overtone_mix: float = 0.14,
    air_friction: float = 0.08,
    rng: random.Random | None = None,
) -> None:
    """Steady-pitch bowed frosted crystal / felt-touched singing glass."""
    n = len(left)
    i0 = int(round(start_s * SAMPLE_RATE))
    length = min(n - i0, int(round(dur_s * SAMPLE_RATE)))
    if length <= 16:
        return
    r = rng or random.Random(81)
    gl = amp * math.cos((pan + 1.0) * math.pi * 0.25)
    gr = amp * math.sin((pan + 1.0) * math.pi * 0.25)

    ph_a = ph_b = ph_2 = ph_3 = 0.0
    svf_f = Svf()
    for k in range(length):
        t = k / SAMPLE_RATE
        if t < attack_s:
            atk = 0.5 * (1.0 - math.cos(math.pi * t / attack_s))
            dec = 1.0
        else:
            atk = 1.0
            rel_u = (t - attack_s) / max(1e-6, dur_s - attack_s)
            dec = (0.5 * (1.0 + math.cos(math.pi * min(1.0, rel_u)))) ** 1.45

        env = atk * dec
        ph_a += TWO_PI * freq_hz / SAMPLE_RATE
        ph_b += TWO_PI * (freq_hz + 1.1) / SAMPLE_RATE
        ph_2 += TWO_PI * (freq_hz * 2.756) / SAMPLE_RATE
        ph_3 += TWO_PI * (freq_hz * 5.404) / SAMPLE_RATE

        _, bp, _ = svf_f.step(r.uniform(-1.0, 1.0), freq_hz * 1.5, 4.5)
        body = (
            0.62 * math.sin(ph_a)
            + 0.38 * math.sin(ph_b)
            + overtone_mix * math.sin(ph_2) * math.exp(-t / max(0.03, dur_s * 0.28))
            + (overtone_mix * 0.28) * math.sin(ph_3) * math.exp(-t / max(0.02, dur_s * 0.14))
            + bp * air_friction * math.exp(-t / max(0.03, dur_s * 0.35))
        ) * env

        left[i0 + k] += body * gl
        right[i0 + k] += body * gr


def add_velvet_air(
    left: list[float],
    right: list[float],
    start_s: float,
    dur_s: float,
    fc_start: float,
    fc_end: float,
    amp: float,
    pan_start: float = -0.30,
    pan_end: float = 0.30,
    peak_frac: float = 0.42,
    rng: random.Random | None = None,
) -> None:
    """Silky, ultra-quiet physical cloth/mist air breath with smooth bell envelope."""
    n = len(left)
    i0 = int(round(start_s * SAMPLE_RATE))
    length = min(n - i0, int(round(dur_s * SAMPLE_RATE)))
    if length <= 16:
        return
    r = rng or random.Random(91)
    svf_l, svf_r = Svf(), Svf()
    sl = sr_s = 0.0
    for k in range(length):
        u = k / length
        if u < peak_frac:
            env = 0.5 * (1.0 - math.cos(math.pi * u / peak_frac))
        else:
            env = (0.5 * (1.0 + math.cos(math.pi * (u - peak_frac) / (1.0 - peak_frac)))) ** 1.35

        sl = 0.88 * sl + 0.12 * r.uniform(-1.0, 1.0)
        sr_s = 0.88 * sr_s + 0.12 * r.uniform(-1.0, 1.0)
        sc = 0.5 * (1.0 - math.cos(math.pi * u))
        fc = fc_start + (fc_end - fc_start) * sc
        _, bl, _ = svf_l.step(sl, fc, 1.8)
        _, br, _ = svf_r.step(sr_s, fc * 1.04, 1.8)

        pan = pan_start + (pan_end - pan_start) * u
        gl = amp * math.cos((pan + 1.0) * math.pi * 0.25)
        gr = amp * math.sin((pan + 1.0) * math.pi * 0.25)
        left[i0 + k] += bl * env * gl
        right[i0 + k] += br * env * gr


def finalize_stereo(
    left: list[float],
    right: list[float],
    target_dbfs: float = -3.2,
) -> bytes:
    n = len(left)
    hp_l, hp_r = Svf(), Svf()
    lp_l, lp_r = Svf(), Svf()
    cl, cr = [0.0] * n, [0.0] * n
    for i in range(n):
        _, _, hl = hp_l.step(left[i], 130.0, 0.707)
        _, _, hr = hp_r.step(right[i], 130.0, 0.707)
        cl[i], _, _ = lp_l.step(hl, 6500.0, 0.707)
        cr[i], _, _ = lp_r.step(hr, 6500.0, 0.707)

    # Subtract tiny residual DC before fades so endpoints remain strictly zero
    ml = sum(cl) / max(1, n)
    mr = sum(cr) / max(1, n)
    cl = [x - ml for x in cl]
    cr = [x - mr for x in cr]

    fi = min(n, int(0.010 * SAMPLE_RATE))
    fo = min(n, int(0.032 * SAMPLE_RATE))
    for i in range(fi):
        w = 0.5 * (1.0 - math.cos(math.pi * i / fi))
        cl[i] *= w
        cr[i] *= w
    for i in range(fo):
        w = 0.5 * (1.0 + math.cos(math.pi * (i + 1) / fo))
        cl[n - fo + i] *= w
        cr[n - fo + i] *= w

    cl[0] = cr[0] = 0.0
    cl[-1] = cr[-1] = 0.0

    peak = max(max(abs(x) for x in cl), max(abs(x) for x in cr), 1e-9)
    gain = (10.0 ** (target_dbfs / 20.0)) / peak
    pcm = array.array("h")
    for lv, rv in zip(cl, cr):
        pcm.append(max(-32767, min(32767, int(round(lv * gain * 32767.0)))))
        pcm.append(max(-32767, min(32767, int(round(rv * gain * 32767.0)))))
    return pcm.tobytes()


def synth_portal_open() -> bytes:
    n = int(0.320 * SAMPLE_RATE)
    rng = random.Random(411)
    l, r = [0.0] * n, [0.0] * n
    add_velvet_air(l, r, 0.005, 0.280, 750.0, 2400.0, amp=0.58, pan_start=-0.35, pan_end=0.35, peak_frac=0.40, rng=rng)
    add_bowed_crystal(l, r, 0.018, 0.275, 739.99, amp=0.34, pan=-0.18, attack_s=0.068, overtone_mix=0.10, air_friction=0.07, rng=rng)
    add_bowed_crystal(l, r, 0.056, 0.250, 1108.73, amp=0.28, pan=0.20, attack_s=0.064, overtone_mix=0.12, air_friction=0.06, rng=rng)
    l, r = velvet_room(l, r, wet=0.24, fb=0.44, damp=4400.0)
    return finalize_stereo(l, r, target_dbfs=-3.2)


def synth_portal_swallow() -> bytes:
    n = int(0.340 * SAMPLE_RATE)
    rng = random.Random(412)
    l, r = [0.0] * n, [0.0] * n
    add_velvet_air(l, r, 0.005, 0.250, 2200.0, 580.0, amp=0.68, pan_start=-0.42, pan_end=0.0, peak_frac=0.44, rng=rng)
    add_bowed_crystal(l, r, 0.065, 0.250, 554.37, amp=0.36, pan=0.0, attack_s=0.052, overtone_mix=0.08, air_friction=0.06, rng=rng)
    add_bowed_crystal(l, r, 0.100, 0.220, 830.61, amp=0.24, pan=0.14, attack_s=0.048, overtone_mix=0.10, air_friction=0.05, rng=rng)
    l, r = velvet_room(l, r, wet=0.24, fb=0.42, damp=4000.0)
    return finalize_stereo(l, r, target_dbfs=-3.2)


def synth_incoming_arrive() -> bytes:
    n = int(0.360 * SAMPLE_RATE)
    rng = random.Random(413)
    l, r = [0.0] * n, [0.0] * n
    add_bowed_crystal(l, r, 0.006, 0.250, 739.99, amp=0.44, pan=-0.20, attack_s=0.024, overtone_mix=0.14, air_friction=0.06, rng=rng)
    add_bowed_crystal(l, r, 0.082, 0.265, 1108.73, amp=0.52, pan=0.22, attack_s=0.026, overtone_mix=0.16, air_friction=0.06, rng=rng)
    add_velvet_air(l, r, 0.020, 0.220, 1200.0, 2600.0, amp=0.18, pan_start=-0.20, pan_end=0.22, peak_frac=0.42, rng=rng)
    l, r = velvet_room(l, r, wet=0.26, fb=0.46, damp=4500.0)
    return finalize_stereo(l, r, target_dbfs=-3.0)


def synth_cancel_dismiss() -> bytes:
    n = int(0.250 * SAMPLE_RATE)
    rng = random.Random(414)
    l, r = [0.0] * n, [0.0] * n
    add_bowed_crystal(l, r, 0.006, 0.165, 554.37, amp=0.38, pan=0.14, attack_s=0.026, overtone_mix=0.05, air_friction=0.05, rng=rng)
    add_bowed_crystal(l, r, 0.058, 0.180, 415.30, amp=0.46, pan=-0.14, attack_s=0.030, overtone_mix=0.04, air_friction=0.05, rng=rng)
    add_velvet_air(l, r, 0.008, 0.195, 1300.0, 480.0, amp=0.28, pan_start=0.18, pan_end=-0.18, peak_frac=0.38, rng=rng)
    l, r = velvet_room(l, r, wet=0.16, fb=0.32, damp=3200.0)
    return finalize_stereo(l, r, target_dbfs=-3.2)


def synth_clipboard_tick() -> bytes:
    n = int(0.145 * SAMPLE_RATE)
    rng = random.Random(415)
    l, r = [0.0] * n, [0.0] * n
    add_bowed_crystal(l, r, 0.004, 0.130, 987.77, amp=0.52, pan=0.0, attack_s=0.018, overtone_mix=0.12, air_friction=0.07, rng=rng)
    add_velvet_air(l, r, 0.004, 0.105, 1400.0, 2600.0, amp=0.24, pan_start=-0.12, pan_end=0.12, peak_frac=0.38, rng=rng)
    l, r = velvet_room(l, r, wet=0.12, fb=0.24, damp=3800.0)
    return finalize_stereo(l, r, target_dbfs=-3.2)


def write_wav(path: Path, pcm_bytes: bytes) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with wave.open(str(path), "wb") as wf:
        wf.setnchannels(CHANNELS)
        wf.setsampwidth(SAMPLE_WIDTH)
        wf.setframerate(SAMPLE_RATE)
        wf.writeframes(pcm_bytes)


def inspect_wav(path: Path) -> dict[str, float | int | str]:
    with wave.open(str(path), "rb") as wf:
        ch = wf.getnchannels()
        sw = wf.getsampwidth()
        sr = wf.getframerate()
        nframes = wf.getnframes()
        raw = wf.readframes(nframes)
    total_samples = nframes * ch
    samples = struct.unpack(f"<{total_samples}h", raw)
    peak_int = max((abs(s) for s in samples), default=0)
    peak_dbfs = 20.0 * math.log10(peak_int / 32768.0) if peak_int > 0 else float("-inf")
    rms = math.sqrt(sum(s * s for s in samples) / max(1, total_samples)) / 32768.0
    rms_dbfs = 20.0 * math.log10(rms) if rms > 0 else float("-inf")
    dc = (sum(samples) / max(1, total_samples)) / 32768.0
    file_bytes = os.path.getsize(path)
    sha256 = hashlib.sha256(path.read_bytes()).hexdigest()
    return {
        "channels": ch,
        "sampwidth": sw,
        "framerate": sr,
        "frames": nframes,
        "duration_ms": (nframes * 1000.0) / sr,
        "peak_dbfs": peak_dbfs,
        "rms_dbfs": rms_dbfs,
        "dc_offset": dc,
        "start_peak": max(abs(samples[0]), abs(samples[1])) if len(samples) >= 2 else 0,
        "end_peak": max(abs(samples[-2]), abs(samples[-1])) if len(samples) >= 2 else 0,
        "bytes": file_bytes,
        "sha256": sha256,
    }


def main() -> None:
    repo_root = Path(__file__).resolve().parent.parent
    desktop_dir = repo_root / "desktop-tauri" / "src" / "renderer" / "assets" / "sfx"
    android_dir = repo_root / "android" / "app" / "src" / "main" / "res" / "raw"

    specs: list[tuple[str, Callable[[], bytes]]] = [
        ("portal_open", synth_portal_open),
        ("portal_swallow", synth_portal_swallow),
        ("incoming_arrive", synth_incoming_arrive),
        ("cancel_dismiss", synth_cancel_dismiss),
        ("clipboard_tick", synth_clipboard_tick),
    ]

    total_bytes = 0
    print(f"{'Cue':<18} {'Dur(ms)':>8} {'Peak(dBFS)':>11} {'RMS(dBFS)':>10} {'DC':>9} {'Bytes':>8}  Status")
    print("-" * 78)

    for name, synth_fn in specs:
        pcm = synth_fn()
        desktop_path = desktop_dir / f"{name}.wav"
        android_path = android_dir / f"sfx_{name}.wav"
        write_wav(desktop_path, pcm)
        write_wav(android_path, pcm)

        d_info = inspect_wav(desktop_path)
        a_info = inspect_wav(android_path)

        assert d_info["channels"] == CHANNELS, f"{name}: expected stereo"
        assert d_info["sampwidth"] == SAMPLE_WIDTH, f"{name}: expected 16-bit PCM"
        assert d_info["framerate"] == SAMPLE_RATE, f"{name}: expected {SAMPLE_RATE} Hz"
        assert -12.0 < float(d_info["peak_dbfs"]) < -1.0, (
            f"{name}: peak {d_info['peak_dbfs']:.2f} dBFS out of safe range"
        )
        assert abs(float(d_info["dc_offset"])) < 0.002, (
            f"{name}: DC offset {d_info['dc_offset']:.6f} too high"
        )
        assert d_info["start_peak"] == 0 and d_info["end_peak"] == 0, (
            f"{name}: non-zero endpoints ({d_info['start_peak']}, {d_info['end_peak']})"
        )
        assert d_info["sha256"] == a_info["sha256"], f"{name}: desktop/android mismatch"

        total_bytes += int(d_info["bytes"])
        print(
            f"{name:<18} {float(d_info['duration_ms']):>8.1f} "
            f"{float(d_info['peak_dbfs']):>11.2f} {float(d_info['rms_dbfs']):>10.2f} "
            f"{float(d_info['dc_offset']):>+9.5f} {int(d_info['bytes']):>8d}  OK (identical)"
        )

    print("-" * 78)
    print(f"Total size (5 WAVs): {total_bytes} bytes ({total_bytes / 1024.0:.2f} KB)")
    assert total_bytes < MAX_TOTAL_BYTES, (
        f"Total size {total_bytes} exceeds limit {MAX_TOTAL_BYTES}"
    )


if __name__ == "__main__":
    main()
