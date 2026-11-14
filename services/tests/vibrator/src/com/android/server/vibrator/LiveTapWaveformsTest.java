/*
 * Copyright (C) 2026 The Android Open Source Project
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.server.vibrator;

import static com.google.common.truth.Truth.assertThat;

import android.os.VibrationEffect;

import org.junit.Test;

public class LiveTapWaveformsTest {
    @Test
    public void shortPulse_acceptsOneShotAndZeroDelay() {
        assertThat(isShortPulse(VibrationEffect.createOneShot(1, 255))).isTrue();
        assertThat(isShortPulse(VibrationEffect.createWaveform(new long[] {0, 102}, -1))).isTrue();
        assertThat(isShortPulse(VibrationEffect.createOneShot(103, 255))).isFalse();
    }

    @Test
    public void shortPulse_preservesEnvelopeGapsAndRepeats() {
        assertThat(isShortPulse(VibrationEffect.createWaveform(
                new long[] {1, 2}, new int[] {50, 255}, -1))).isFalse();
        assertThat(isShortPulse(VibrationEffect.createWaveform(
                new long[] {0, 10, 15, 10}, -1))).isFalse();
        assertThat(isShortPulse(VibrationEffect.createWaveform(new long[] {5, 10}, -1))).isFalse();
        assertThat(isShortPulse(VibrationEffect.createWaveform(new long[] {0, 10}, 0))).isFalse();
        assertThat(isShortPulse(VibrationEffect.createWaveform(
                new long[] {10}, new int[] {255}, 0))).isFalse();
        assertThat(isShortPulse(VibrationEffect.createWaveform(new long[] {10}, -1))).isFalse();
    }

    private static boolean isShortPulse(VibrationEffect effect) {
        return LiveTapWaveforms.isShortPulse((VibrationEffect.Composed) effect);
    }
}
