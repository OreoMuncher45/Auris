// Host test for the loop mix renderer's per-span gains. Not part of the app
// build; run native/loopmix/test/run.sh (any C++17 compiler).
#include <cmath>
#include <cstdio>

#include "loopmix/loop_mix_renderer.h"

using bitchord::loopmix::Envelope;
using bitchord::loopmix::spanGains;

static int failures = 0;

static void expectNear(const char* what, double got, double want, double tolerance) {
  if (std::fabs(got - want) > tolerance) {
    std::printf("FAIL %s: got %.6f, want %.6f\n", what, got, want);
    ++failures;
  }
}

int main() {
  const double sr = 1000;  // 1 ms per frame: breakpoints land on whole frames.

  // The outgoing deck's shape: silent before 0, opens over 10 ms to 1, holds.
  Envelope gain;
  gain.times = {-0.010, 0.0, 0.050};
  gain.values = {0.f, 1.f, 1.f};

  // A 64-frame control span straddling the 0 s breakpoint: frames -32..31.
  float out[64];
  spanGains(gain, -32, 64, sr, out);
  for (int i = 0; i < 64; ++i) {
    const double t = (-32 + i) / sr;
    expectNear("span across a breakpoint follows the envelope", out[i], gain.at(t), 1e-6);
  }
  // Every frame from 0 on is at full gain; a straight line across the bend gave less.
  for (int i = 32; i < 64; ++i) expectNear("full gain past the bend", out[i], 1.0, 1e-6);
  // And silence before the ramp starts.
  for (int i = 0; i < 22; ++i) expectNear("silent before the ramp", out[i], 0.0, 1e-6);

  // A span with no breakpoint inside: the straight ramp, as before.
  Envelope ramp;
  ramp.times = {0.0, 1.0};
  ramp.values = {0.f, 1.f};
  spanGains(ramp, 100, 64, sr, out);
  for (int i = 0; i < 64; ++i) {
    const float g0 = ramp.at(0.100), g1 = ramp.at(0.164);
    expectNear("straight ramp without a bend", out[i], g0 + (g1 - g0) * (float(i) / 64), 1e-7);
  }

  // No envelope: unity.
  Envelope none;
  spanGains(none, 0, 64, sr, out);
  for (int i = 0; i < 64; ++i) expectNear("unity without an envelope", out[i], 1.0, 0);

  // bendsWithin is strict at the span's ends.
  expectNear("breakpoint at the span start is not inside", ramp.bendsWithin(0.0, 0.5), 0, 0);
  expectNear("breakpoint inside", gain.bendsWithin(-0.001, 0.001), 1, 0);

  if (failures == 0) std::printf("span_gains_test: all passed\n");
  return failures == 0 ? 0 : 1;
}
