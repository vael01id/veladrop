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
# Procedural pure-stdlib DSP synthesis for Vela's 5 tactile UI sound cues.
# Outputs identical 32 kHz mono 16-bit PCM WAV files for Desktop and Android.

from __future__ import annotations

import hashlib
import math
import os
import random
import struct
import wave
from pathlib import Path
from typing import Callable

SAMPLE_RATE = 32_000
CHANNELS = 1
SAMPLE_WIDTH = 2
MAX_TOTAL_BYTES = 75 * 1024
BASE_SEED = 20260905
TWO_PI = 2.0 * math.pi


class SvfFilter:
    """Zero-delay feedback state-variable filter stable under smooth modulation."""

    def __init__(self, sample_rate: int = SAMPLE_RATE) -> None:
        self.sr = float(sample_rate)
        self.ic1eq = 0.0
        self.ic2eq = 0.0

    def step(self, x: float, cutoff_hz: float, q: float) -> tuple[float, float, float]:
        fc = max(20.0, min(cutoff_hz, 0.44 * self.sr))
        q_safe = max(0.5, q)
        g = math.tan(math.pi * fc / self.sr)
        k = 1.0 / q_safe
        a1 = 1.0 / (1.0 + g * (g + k))
        a2 = g * a1
        a3 = g * a2

        v3 = x - self.ic2eq
        v1 = a1 * self.ic1eq + a2 * v3
        v2 = self.ic2eq + a2 * self.ic1eq + a3 * v3
        self.ic1eq = 2.0 * v1 - self.ic1eq
        self.ic2eq = 2.0 * v2 - self.ic2eq

        lp = v2
        bp = k * v1  # Unity peak gain at resonance
        hp = x - k * v1 - v2
        return lp, bp, hp


class BiquadFilter:
    """Audio EQ Cookbook Direct Form II Transposed biquad filter."""

    def __init__(self, b0: float, b1: float, b2: float, a1: float, a2: float) -> None:
        self.b0 = b0
        self.b1 = b1
        self.b2 = b2
        self.a1 = a1
        self.a2 = a2
        self.z1 = 0.0
        self.z2 = 0.0

    @classmethod
    def lowpass(cls, cutoff_hz: float, q: float = 0.7071, sr: int = SAMPLE_RATE) -> "BiquadFilter":
        fc = max(20.0, min(cutoff_hz, 0.45 * sr))
        w0 = TWO_PI * fc / sr
        cos_w0 = math.cos(w0)
        alpha = math.sin(w0) / (2.0 * max(0.1, q))
        a0 = 1.0 + alpha
        return cls(
            b0=((1.0 - cos_w0) * 0.5) / a0,
            b1=(1.0 - cos_w0) / a0,
            b2=((1.0 - cos_w0) * 0.5) / a0,
            a1=(-2.0 * cos_w0) / a0,
            a2=(1.0 - alpha) / a0,
        )

    @classmethod
    def bandpass(cls, center_hz: float, q: float = 2.0, sr: int = SAMPLE_RATE) -> "BiquadFilter":
        fc = max(20.0, min(center_hz, 0.45 * sr))
        w0 = TWO_PI * fc / sr
        cos_w0 = math.cos(w0)
        alpha = math.sin(w0) / (2.0 * max(0.1, q))
        a0 = 1.0 + alpha
        return cls(
            b0=alpha / a0,
            b1=0.0,
            b2=-alpha / a0,
            a1=(-2.0 * cos_w0) / a0,
            a2=(1.0 - alpha) / a0,
        )

    def process_sample(self, x: float) -> float:
        y = self.b0 * x + self.z1
        self.z1 = self.b1 * x - self.a1 * y + self.z2
        self.z2 = self.b2 * x - self.a2 * y
        return y

    def process(self, samples: list[float]) -> list[float]:
        return [self.process_sample(x) for x in samples]


def one_pole_lowpass(samples: list[float], cutoff_hz: float, sr: int = SAMPLE_RATE) -> list[float]:
    fc = max(20.0, min(cutoff_hz, 0.45 * sr))
    alpha = 1.0 - math.exp(-TWO_PI * fc / sr)
    out = [0.0] * len(samples)
    y = 0.0
    for i, x in enumerate(samples):
        y += alpha * (x - y)
        out[i] = y
    return out


def remove_dc(samples: list[float], r: float = 0.995) -> list[float]:
    """First-order DC blocker (~25 Hz HPF at 32 kHz) plus exact mean subtraction."""
    blocked = [0.0] * len(samples)
    prev_x = 0.0
    prev_y = 0.0
    for i, x in enumerate(samples):
        y = x - prev_x + r * prev_y
        blocked[i] = y
        prev_x = x
        prev_y = y
    mean = sum(blocked) / max(1, len(blocked))
    return [x - mean for x in blocked]


def raised_cosine_attack(t: float, attack_s: float) -> float:
    if t <= 0.0:
        return 0.0
    if attack_s <= 0.0 or t >= attack_s:
        return 1.0
    return 0.5 * (1.0 - math.cos(math.pi * t / attack_s))


def apply_cosine_fades(samples: list[float], fade_in_ms: float, fade_out_ms: float) -> list[float]:
    n = len(samples)
    out = list(samples)
    fi = min(n, max(1, int(round(fade_in_ms * SAMPLE_RATE / 1000.0))))
    fo = min(n, max(1, int(round(fade_out_ms * SAMPLE_RATE / 1000.0))))
    for i in range(fi):
        out[i] *= 0.5 * (1.0 - math.cos(math.pi * i / fi))
    for i in range(fo):
        idx = n - fo + i
        out[idx] *= 0.5 * (1.0 + math.cos(math.pi * (i + 1) / fo))
    return out


def add_micro_reflections(
    samples: list[float],
    taps: list[tuple[float, float]],
    damping_hz: float = 4200.0,
) -> list[float]:
    """Add subtle damped early reflections for organic glass chamber warmth."""
    n = len(samples)
    wet = [0.0] * n
    for delay_ms, gain in taps:
        d = int(round(delay_ms * SAMPLE_RATE / 1000.0))
        if d <= 0 or d >= n:
            continue
        for i in range(d, n):
            wet[i] += samples[i - d] * gain
    wet = one_pole_lowpass(wet, damping_hz)
    return [samples[i] + wet[i] for i in range(n)]


def soft_saturate(samples: list[float], drive: float = 1.15) -> list[float]:
    if drive <= 0.0:
        return list(samples)
    norm = math.tanh(drive)
    return [math.tanh(x * drive) / norm for x in samples]


def normalize_peak(samples: list[float], target_dbfs: float = -2.0) -> list[float]:
    peak = max((abs(x) for x in samples), default=0.0)
    if peak <= 1e-12:
        raise ValueError("Synthesized buffer is silent")
    gain = (10.0 ** (target_dbfs / 20.0)) / peak
    return [x * gain for x in samples]


def finalize_buffer(
    samples: list[float],
    fade_in_ms: float,
    fade_out_ms: float,
    target_dbfs: float,
    lowpass_hz: float | None = None,
    drive: float = 0.0,
) -> list[float]:
    buf = remove_dc(samples)
    if lowpass_hz is not None:
        buf = one_pole_lowpass(buf, lowpass_hz)
    if drive > 0.0:
        peak = max((abs(x) for x in buf), default=1.0)
        if peak > 1e-12:
            buf = soft_saturate([x / peak for x in buf], drive=drive)
    buf = remove_dc(buf)
    buf = apply_cosine_fades(buf, fade_in_ms=fade_in_ms, fade_out_ms=fade_out_ms)
    return normalize_peak(buf, target_dbfs=target_dbfs)


def mix_modal_pluck(
    buf: list[float],
    onset_s: float,
    base_freq: float,
    partials: list[tuple[float, float, float]],
    attack_s: float,
    amp: float,
    pitch_bend_ratio: float = 0.0,
    pitch_bend_tau: float = 0.020,
) -> None:
    """Synthesize a warm organic glass/pearl modal tone with phase integration."""
    n = len(buf)
    start = int(round(onset_s * SAMPLE_RATE))
    if start >= n:
        return
    inv_sr = 1.0 / SAMPLE_RATE
    for ratio, rel_amp, tau in partials:
        phase = 0.0
        for i in range(start, n):
            t = (i - start) * inv_sr
            env = raised_cosine_attack(t, attack_s) * math.exp(-t / tau)
            if env < 1e-6 and t > attack_s:
                break
            glide = 1.0 + pitch_bend_ratio * math.exp(-t / pitch_bend_tau)
            freq = base_freq * ratio * glide
            phase += TWO_PI * freq * inv_sr
            buf[i] += amp * rel_amp * env * math.sin(phase)


def mix_mallet_noise(
    buf: list[float],
    rng: random.Random,
    onset_s: float,
    duration_s: float,
    center_hz: float,
    q: float,
    amp: float,
) -> None:
    """Add a short bandpass-filtered felt/wood mallet transient at note onset."""
    n = len(buf)
    start = int(round(onset_s * SAMPLE_RATE))
    length = min(n - start, max(8, int(round((duration_s + 0.015) * SAMPLE_RATE))))
    if start >= n or length <= 0:
        return
    bp = BiquadFilter.bandpass(center_hz, q=q)
    inv_sr = 1.0 / SAMPLE_RATE
    for j in range(length):
        t = j * inv_sr
        if t < duration_s:
            u = t / duration_s
            env = math.sin(math.pi * u) ** 1.5
            noise = rng.uniform(-1.0, 1.0) * env
        else:
            noise = 0.0
        buf[start + j] += amp * bp.process_sample(noise)


def synth_portal_open(rng: random.Random) -> list[float]:
    """180 ms: soft airy glass shimmer + gentle upward filtered breath sweep."""
    dur_s = 0.180
    n = int(round(dur_s * SAMPLE_RATE))
    buf = [0.0] * n
    inv_sr = 1.0 / SAMPLE_RATE

    # Layer 1: silky upward filtered breath sweep (dual resonant bands)
    svf_warm = SvfFilter()
    svf_air = SvfFilter()
    for i in range(n):
        t = i * inv_sr
        u = t / dur_s
        noise = rng.uniform(-1.0, 1.0)
        # Smooth upward sweep from warm midrange into airy glass sparkle
        fc_warm = 850.0 * ((3.4) ** (u ** 0.85))
        fc_air = 2400.0 * ((2.4) ** (u ** 0.90))
        _, bp_warm, _ = svf_warm.step(noise, fc_warm, q=2.8)
        _, bp_air, _ = svf_air.step(noise, fc_air, q=3.4)
        breath_env = (math.sin(math.pi * min(1.0, u / 0.92)) ** 1.35) * math.exp(-t / 0.115)
        buf[i] += breath_env * (0.28 * bp_warm + 0.22 * bp_air)

    # Layer 2: staggered upward Dmaj9 crystalline shimmer (D5 -> A5 -> E6 -> F#6)
    mix_modal_pluck(
        buf,
        onset_s=0.004,
        base_freq=587.33,  # D5 warm glass anchor
        partials=[
            (1.0, 0.90, 0.062),
            (2.002, 0.30, 0.036),
            (2.996, 0.11, 0.020),
        ],
        attack_s=0.015,
        amp=0.36,
        pitch_bend_ratio=-0.022,
        pitch_bend_tau=0.018,
    )
    mix_modal_pluck(
        buf,
        onset_s=0.018,
        base_freq=880.00,  # A5 fifth bloom
        partials=[
            (1.0, 1.00, 0.068),
            (1.003, 0.18, 0.060),  # Subtle shimmer beating
            (2.004, 0.28, 0.034),
            (2.756, 0.09, 0.018),  # Organic glass bar partial
        ],
        attack_s=0.014,
        amp=0.44,
        pitch_bend_ratio=-0.016,
        pitch_bend_tau=0.016,
    )
    mix_modal_pluck(
        buf,
        onset_s=0.034,
        base_freq=1318.51,  # E6 celestial ninth shimmer
        partials=[
            (1.0, 0.92, 0.064),
            (1.0028, 0.22, 0.058),
            (2.003, 0.20, 0.026),
        ],
        attack_s=0.014,
        amp=0.38,
        pitch_bend_ratio=-0.012,
        pitch_bend_tau=0.014,
    )
    mix_modal_pluck(
        buf,
        onset_s=0.050,
        base_freq=1479.98,  # F#6 luminous upper sparkle
        partials=[
            (1.0, 0.72, 0.054),
            (1.189, 0.26, 0.044),  # Whisper of A6
        ],
        attack_s=0.016,
        amp=0.19,
    )

    buf = add_micro_reflections(buf, [(18.0, 0.16), (33.0, 0.08)], damping_hz=5200.0)
    return finalize_buffer(
        buf,
        fade_in_ms=6.0,
        fade_out_ms=34.0,
        target_dbfs=-2.0,
        lowpass_hz=8600.0,
        drive=1.10,
    )


def synth_portal_swallow(rng: random.Random) -> list[float]:
    """260 ms: soft magnetic sub-whoosh blending into warm glassy absorption resonance."""
    dur_s = 0.260
    n = int(round(dur_s * SAMPLE_RATE))
    buf = [0.0] * n
    inv_sr = 1.0 / SAMPLE_RATE

    # Arc A (0-185 ms): smooth descending magnetic sub-whoosh + velvety suction air
    phase_sub = 0.0
    phase_harm = 0.0
    svf_whoosh = SvfFilter()
    for i in range(n):
        t = i * inv_sr
        u = t / dur_s

        # Exponential downward glide 295 Hz -> 84 Hz
        glide_u = min(1.0, t / 0.185)
        f_sub = 295.0 * ((84.0 / 295.0) ** (glide_u ** 0.78))
        phase_sub += TWO_PI * f_sub * inv_sr
        phase_harm += TWO_PI * (2.0 * f_sub) * inv_sr

        sub_env = raised_cosine_attack(t, 0.024) * math.exp(-((max(0.0, t - 0.048) / 0.078) ** 1.6))
        sub_sig = math.sin(phase_sub) + 0.22 * math.sin(phase_harm)
        buf[i] += 0.62 * sub_env * sub_sig

        # Soft downward resonant air draw 1950 Hz -> 320 Hz
        noise = rng.uniform(-1.0, 1.0)
        f_air = 1950.0 * ((320.0 / 1950.0) ** (u ** 0.72))
        _, bp_air, _ = svf_whoosh.step(noise, f_air, q=2.3)
        air_env = raised_cosine_attack(t, 0.022) * math.exp(-((max(0.0, t - 0.042) / 0.072) ** 1.5))
        buf[i] += 0.26 * air_env * bp_air

    # Arc B (68-260 ms): warm glassy absorption lock-in resonance (D4 / A4 / D5 / A5)
    mix_modal_pluck(
        buf,
        onset_s=0.068,
        base_freq=293.66,  # D4 plush low-mid body
        partials=[
            (1.0, 0.85, 0.088),
            (1.5, 0.55, 0.078),  # A4 warm fifth
        ],
        attack_s=0.026,
        amp=0.38,
        pitch_bend_ratio=-0.045,
        pitch_bend_tau=0.028,
    )
    mix_modal_pluck(
        buf,
        onset_s=0.078,
        base_freq=587.33,  # D5 liquid glass bloom
        partials=[
            (1.0, 1.00, 0.082),
            (1.0035, 0.18, 0.072),
            (1.498, 0.42, 0.064),  # A5 halo
            (2.003, 0.22, 0.036),
            (2.756, 0.08, 0.020),
        ],
        attack_s=0.022,
        amp=0.46,
        pitch_bend_ratio=-0.060,
        pitch_bend_tau=0.026,
    )

    buf = add_micro_reflections(buf, [(21.0, 0.14), (39.0, 0.07)], damping_hz=3800.0)
    return finalize_buffer(
        buf,
        fade_in_ms=8.0,
        fade_out_ms=44.0,
        target_dbfs=-1.9,
        lowpass_hz=7200.0,
        drive=1.22,
    )


def synth_incoming_arrive(rng: random.Random) -> list[float]:
    """220 ms: subtle 2-note pearl glass chime (signature Vela D5 -> A5/E6 interval)."""
    dur_s = 0.220
    n = int(round(dur_s * SAMPLE_RATE))
    buf = [0.0] * n

    # Note 1 (0 ms): warm pearl glass D5 (587.33 Hz) with soft marimba undertone
    mix_mallet_noise(buf, rng, onset_s=0.001, duration_s=0.0045, center_hz=1850.0, q=2.2, amp=0.14)
    mix_modal_pluck(
        buf,
        onset_s=0.001,
        base_freq=587.33,  # D5
        partials=[
            (0.5, 0.15, 0.038),   # D4 subtle warmth
            (1.0, 1.00, 0.048),   # Fundamental
            (2.002, 0.30, 0.026), # Pearl octave
            (2.756, 0.09, 0.014), # Organic glass bar partial
            (3.998, 0.04, 0.009), # Delicate quartz ping
        ],
        attack_s=0.0035,
        amp=0.50,
        pitch_bend_ratio=0.006,
        pitch_bend_tau=0.008,
    )

    # Note 2 (66 ms): luminous fifth A5 (880.00 Hz) + delicate E6 (9th) shimmer halo
    mix_mallet_noise(buf, rng, onset_s=0.066, duration_s=0.0040, center_hz=2550.0, q=2.4, amp=0.13)
    mix_modal_pluck(
        buf,
        onset_s=0.066,
        base_freq=880.00,  # A5
        partials=[
            (0.5, 0.14, 0.058),    # A4 warm support
            (1.0, 1.00, 0.076),    # Fundamental
            (1.0028, 0.18, 0.066), # Pearl beating shimmer
            (1.500, 0.30, 0.058),  # E6 signature Vela ninth halo
            (2.003, 0.26, 0.032),  # Crystal octave
            (2.758, 0.09, 0.016),  # Glass overtone
        ],
        attack_s=0.0035,
        amp=0.62,
        pitch_bend_ratio=0.005,
        pitch_bend_tau=0.008,
    )

    buf = add_micro_reflections(buf, [(16.0, 0.16), (29.0, 0.08), (44.0, 0.04)], damping_hz=5000.0)
    return finalize_buffer(
        buf,
        fade_in_ms=2.5,
        fade_out_ms=42.0,
        target_dbfs=-2.0,
        lowpass_hz=9200.0,
        drive=1.12,
    )


def synth_cancel_dismiss(rng: random.Random) -> list[float]:
    """150 ms: soft downward muted glass/felt tap with damped wooden-glass body."""
    dur_s = 0.150
    n = int(round(dur_s * SAMPLE_RATE))
    buf = [0.0] * n
    inv_sr = 1.0 / SAMPLE_RATE

    # Soft felt mallet impact burst
    mix_mallet_noise(buf, rng, onset_s=0.001, duration_s=0.0075, center_hz=820.0, q=1.5, amp=0.38)

    # Damped wooden-glass body with smooth downward pitch drop
    modes = [
        # (start_hz, end_hz, pitch_tau, amp_tau, weight)
        (235.0, 168.0, 0.048, 0.034, 0.44),  # Warm hollow wood body
        (455.0, 318.0, 0.044, 0.038, 0.85),  # Primary frosted glass tap
        (912.0, 720.0, 0.026, 0.016, 0.22),  # Muted glass partial
        (1340.0, 1120.0, 0.018, 0.009, 0.07), # Brief frosted click edge
    ]
    for f_start, f_end, p_tau, a_tau, weight in modes:
        phase = 0.0
        for i in range(n):
            t = i * inv_sr
            freq = f_end + (f_start - f_end) * math.exp(-t / p_tau)
            phase += TWO_PI * freq * inv_sr
            env = raised_cosine_attack(t, 0.003) * math.exp(-t / a_tau)
            buf[i] += weight * env * math.sin(phase)

    # Subtle secondary damped settle resonance at 36 ms
    mix_modal_pluck(
        buf,
        onset_s=0.036,
        base_freq=293.66,  # D4 soft settle
        partials=[
            (1.0, 0.80, 0.028),
            (1.98, 0.14, 0.012),
        ],
        attack_s=0.006,
        amp=0.14,
        pitch_bend_ratio=0.08,
        pitch_bend_tau=0.022,
    )

    buf = BiquadFilter.lowpass(2900.0, q=0.72).process(buf)
    return finalize_buffer(
        buf,
        fade_in_ms=2.5,
        fade_out_ms=30.0,
        target_dbfs=-2.2,
        lowpass_hz=3600.0,
        drive=1.18,
    )


def synth_clipboard_tick(rng: random.Random) -> list[float]:
    """68 ms: ultra-soft tactile micro-tick (crisp yet soft damped glass click)."""
    dur_s = 0.068
    n = int(round(dur_s * SAMPLE_RATE))
    buf = [0.0] * n
    inv_sr = 1.0 / SAMPLE_RATE

    # Crisp yet soft damped felt-on-glass micro impulse
    mix_mallet_noise(buf, rng, onset_s=0.0008, duration_s=0.0032, center_hz=2350.0, q=3.0, amp=0.40)

    # Tactile damped glass click modes (fast clean decay, warm round body)
    modes = [
        (790.0, 620.0, 0.010, 0.0115, 0.72),   # Round micro-body
        (1760.0, 1690.0, 0.008, 0.0075, 0.48), # Soft glass ping (A6-ish)
        (3510.0, 3420.0, 0.005, 0.0040, 0.18), # Silky crisp edge
    ]
    for f_start, f_end, p_tau, a_tau, weight in modes:
        phase = 0.0
        for i in range(n):
            t = i * inv_sr
            freq = f_end + (f_start - f_end) * math.exp(-t / p_tau)
            phase += TWO_PI * freq * inv_sr
            env = raised_cosine_attack(t, 0.0014) * math.exp(-t / a_tau)
            buf[i] += weight * env * math.sin(phase)

    return finalize_buffer(
        buf,
        fade_in_ms=1.2,
        fade_out_ms=16.0,
        target_dbfs=-2.4,
        lowpass_hz=5400.0,
        drive=1.12,
    )


def encode_pcm16(samples: list[float]) -> bytes:
    ints = [max(-32767, min(32767, int(round(x * 32767.0)))) for x in samples]
    return struct.pack(f"<{len(ints)}h", *ints)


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
    samples = struct.unpack(f"<{nframes}h", raw)
    peak_int = max((abs(s) for s in samples), default=0)
    peak_dbfs = 20.0 * math.log10(peak_int / 32768.0) if peak_int > 0 else float("-inf")
    rms = math.sqrt(sum(s * s for s in samples) / max(1, nframes)) / 32768.0
    rms_dbfs = 20.0 * math.log10(rms) if rms > 0 else float("-inf")
    dc = (sum(samples) / max(1, nframes)) / 32768.0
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
        "first_sample": samples[0] if samples else 0,
        "last_sample": samples[-1] if samples else 0,
        "bytes": file_bytes,
        "sha256": sha256,
    }


def main() -> None:
    repo_root = Path(__file__).resolve().parent.parent
    desktop_dir = repo_root / "desktop-tauri" / "src" / "renderer" / "assets" / "sfx"
    android_dir = repo_root / "android" / "app" / "src" / "main" / "res" / "raw"

    specs: list[tuple[str, int, Callable[[random.Random], list[float]]]] = [
        ("portal_open", BASE_SEED + 1, synth_portal_open),
        ("portal_swallow", BASE_SEED + 2, synth_portal_swallow),
        ("incoming_arrive", BASE_SEED + 3, synth_incoming_arrive),
        ("cancel_dismiss", BASE_SEED + 4, synth_cancel_dismiss),
        ("clipboard_tick", BASE_SEED + 5, synth_clipboard_tick),
    ]

    total_bytes = 0
    print(f"{'Cue':<18} {'Dur(ms)':>8} {'Peak(dBFS)':>11} {'RMS(dBFS)':>10} {'DC':>9} {'Bytes':>8}  Status")
    print("-" * 78)

    for name, seed, synth_fn in specs:
        rng = random.Random(seed)
        samples = synth_fn(rng)
        pcm = encode_pcm16(samples)

        desktop_path = desktop_dir / f"{name}.wav"
        android_path = android_dir / f"sfx_{name}.wav"
        write_wav(desktop_path, pcm)
        write_wav(android_path, pcm)

        d_info = inspect_wav(desktop_path)
        a_info = inspect_wav(android_path)

        assert d_info["channels"] == 1, f"{name}: expected mono"
        assert d_info["sampwidth"] == 2, f"{name}: expected 16-bit PCM"
        assert d_info["framerate"] == SAMPLE_RATE, f"{name}: expected {SAMPLE_RATE} Hz"
        assert -12.0 < float(d_info["peak_dbfs"]) < -1.0, (
            f"{name}: peak {d_info['peak_dbfs']:.2f} dBFS out of safe range"
        )
        assert abs(float(d_info["dc_offset"])) < 0.002, (
            f"{name}: DC offset {d_info['dc_offset']:.6f} too high"
        )
        assert d_info["first_sample"] == 0 and d_info["last_sample"] == 0, (
            f"{name}: non-zero endpoints ({d_info['first_sample']}, {d_info['last_sample']})"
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
