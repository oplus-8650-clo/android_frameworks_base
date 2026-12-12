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

import android.annotation.Nullable;
import android.hardware.vibrator.CompositePrimitive;
import android.os.Environment;
import android.os.RichTapVibrationEffect;
import android.os.VibrationAttributes;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.os.vibrator.StepSegment;
import android.util.Slog;
import android.util.SparseArray;
import android.util.Xml;

import com.android.internal.util.XmlUtils;
import com.android.modules.utils.TypedXmlPullParser;

import org.xmlpull.v1.XmlPullParserException;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;

/** Resolves the standard LiveTap effects against the device's ODM waveform map. */
final class LiveTapWaveforms {
    private static final String TAG = "LiveTapWaveforms";

    // Stock effect IDs. The device XML supplies their waveform indices and durations.
    static final int CLICK = 0;
    static final int HEAVY_CLICK = 1;
    static final int THUD = 2;
    static final int DOUBLE_CLICK = 3;
    static final int POP = 49;
    static final int TICK = 68;
    static final int STRONG_GRANULAR = 69;
    private static final int ONEPLUS_TUNE = 204;
    private static final int ONEPLUS_TUNE_RHYTHM = 205;
    private static final int ONEPLUS_NEW_FEELING = 345;
    // Internal keys for the keyboard roles named by the device XML.
    static final int KEYBOARD_LIGHT = -2;
    static final int KEYBOARD_MEDIUM = -3;
    static final int KEYBOARD_STRONG = -4;
    private static final int PRIMITIVE_CLICK = -5;
    static final int MAX_SHORT_DURATION_MS = 102;
    // Stock lets short effects finish on a regular cancellation.
    static final int MAX_FINISH_ON_CANCEL_MS = 66;

    private static final int MIN_MOTOR_LEVEL = 800;
    private static final int STOCK_MIN_TOUCH_LEVEL = 1200;
    private static final int STOCK_NOTIFICATION_MOTOR_LEVEL = 1800;
    private static final int STOCK_TOUCH_MOTOR_LEVEL = 2000;
    private static final int MAX_MOTOR_LEVEL = 2400;
    private static final int MOTOR_LEVEL_STEP = 100;

    record Waveform(int id, int durationMs, boolean rtp, boolean requiresAudioReady) {}

    private static final class Config {
        private static final LiveTapWaveforms INSTANCE = load(
                new File(Environment.getOdmDirectory(), "etc/vibrator"));
    }

    @Nullable
    static LiveTapWaveforms getInstance() {
        return RichTapVibrationEffect.isLivetapDevice() ? Config.INSTANCE : null;
    }

    @Nullable
    static LiveTapWaveforms load(File directory) {
        LiveTapWaveforms config = new LiveTapWaveforms(directory);
        return config.mWaveforms.size() == 0 ? null : config;
    }

    private final SparseArray<Waveform> mWaveforms = new SparseArray<>();

    private LiveTapWaveforms(File directory) {
        read(new File(directory, "effect2waveform.xml"));
        read(new File(directory, "effect_waveform.xml"));
        read(new File(directory, "effect_waveform_override.xml"));
    }

    @Nullable
    Waveform get(int effectId) {
        return mWaveforms.get(effectId);
    }

    static int fromPrebaked(int effectId) {
        return switch (effectId) {
            case VibrationEffect.EFFECT_CLICK -> CLICK;
            case VibrationEffect.EFFECT_DOUBLE_CLICK -> DOUBLE_CLICK;
            case VibrationEffect.EFFECT_TICK, VibrationEffect.EFFECT_TEXTURE_TICK -> TICK;
            case VibrationEffect.EFFECT_HEAVY_CLICK -> HEAVY_CLICK;
            case VibrationEffect.EFFECT_THUD -> THUD;
            case VibrationEffect.EFFECT_POP -> POP;
            default -> -1;
        };
    }

    @Nullable
    Waveform getPrebaked(int effectId, int usage) {
        int stockEffect = fromPrebaked(effectId);
        Waveform fallback = get(stockEffect);
        if (usage == VibrationAttributes.USAGE_IME_FEEDBACK) {
            return switch (stockEffect) {
                case CLICK, TICK -> mWaveforms.get(KEYBOARD_LIGHT, fallback);
                case HEAVY_CLICK -> mWaveforms.get(KEYBOARD_MEDIUM, fallback);
                default -> fallback;
            };
        }
        if (usage == VibrationAttributes.USAGE_RINGTONE && fallback == null) {
            return getRingtone(effectId);
        }
        return fallback;
    }

    @Nullable
    Waveform getRingtone(int effectId) {
        // The audio loop includes the trailing silence in the RTP waveform.
        return switch (effectId) {
            case 6 -> getRingtone(ONEPLUS_TUNE, "OnePlus_tune", 15_412);
            case 7 -> getRingtone(ONEPLUS_TUNE_RHYTHM, "OnePlus_tune_rhythm", 20_845);
            case 8 -> getRingtone(ONEPLUS_NEW_FEELING, "OnePlus_new_feeling", 19_283);
            default -> null;
        };
    }

    @Nullable
    private Waveform getRingtone(int effectId, String name, int loopDurationMs) {
        Waveform waveform = get(effectId);
        if (waveform == null || !waveform.rtp() || !new File(Environment.getProductDirectory(),
                "media/audio/ringtones/" + name + ".ogg").isFile()) {
            return null;
        }
        return new Waveform(waveform.id(), loopDurationMs, true, true);
    }

    @Nullable
    Waveform getPrimitiveWaveform(int primitiveId) {
        return switch (primitiveId) {
            case CompositePrimitive.CLICK -> {
                Waveform click = get(PRIMITIVE_CLICK);
                yield click != null ? click : get(CLICK);
            }
            case CompositePrimitive.LIGHT_TICK, CompositePrimitive.LOW_TICK -> get(TICK);
            case CompositePrimitive.THUD -> get(THUD);
            default -> null;
        };
    }

    static int fromDuration(long milliseconds, boolean keyboard) {
        if (milliseconds <= 12) {
            return keyboard ? KEYBOARD_LIGHT : TICK;
        }
        if (milliseconds <= 52) {
            return keyboard ? KEYBOARD_MEDIUM : HEAVY_CLICK;
        }
        return keyboard ? KEYBOARD_STRONG : STRONG_GRANULAR;
    }

    /** A single timed pulse, including the initial zero delay of createWaveform({0, ms}). */
    static boolean isShortPulse(VibrationEffect.Composed effect) {
        var segments = effect.getSegments();
        if (effect.getRepeatIndex() >= 0 || segments.isEmpty() || segments.size() > 2) {
            return false;
        }
        if (segments.size() == 2 && (!(segments.get(0) instanceof StepSegment delay)
                || delay.getDuration() != 0)) {
            return false;
        }
        return segments.get(segments.size() - 1) instanceof StepSegment pulse
                && pulse.getAmplitude() != 0 && pulse.getDuration() > 0
                && pulse.getDuration() <= MAX_SHORT_DURATION_MS;
    }

    static int motorLevel(float amplitude) {
        return quantizeMotorLevel(amplitude * MAX_MOTOR_LEVEL);
    }

    private static int quantizeMotorLevel(float level) {
        // The driver looks up VMAX and gain by exact 100-point levels.
        int roundedLevel = Math.round(level / MOTOR_LEVEL_STEP) * MOTOR_LEVEL_STEP;
        return Math.max(MIN_MOTOR_LEVEL, Math.min(MAX_MOTOR_LEVEL, roundedLevel));
    }

    static int prebakedMotorLevel(int strength, int usage) {
        boolean feedback = (usage & VibrationAttributes.USAGE_CLASS_MASK)
                == VibrationAttributes.USAGE_CLASS_FEEDBACK;
        if (usage == VibrationAttributes.USAGE_NOTIFICATION
                && strength == VibrationEffect.EFFECT_STRENGTH_MEDIUM) {
            return STOCK_NOTIFICATION_MOTOR_LEVEL;
        }
        return switch (strength) {
            case VibrationEffect.EFFECT_STRENGTH_LIGHT ->
                    feedback ? STOCK_MIN_TOUCH_LEVEL : MIN_MOTOR_LEVEL;
            case VibrationEffect.EFFECT_STRENGTH_MEDIUM -> feedback ? STOCK_TOUCH_MOTOR_LEVEL : 1600;
            default -> MAX_MOTOR_LEVEL;
        };
    }

    static float limitFeedbackAmplitude(float amplitude, int intensity) {
        int limit = switch (intensity) {
            case Vibrator.VIBRATION_INTENSITY_LOW -> STOCK_MIN_TOUCH_LEVEL;
            case Vibrator.VIBRATION_INTENSITY_MEDIUM -> STOCK_TOUCH_MOTOR_LEVEL;
            default -> MAX_MOTOR_LEVEL;
        };
        return Math.min(amplitude, (float) limit / MAX_MOTOR_LEVEL);
    }

    static int primitiveMotorLevel(float scale) {
        // CompositeEffect.scale spans the minimum feelable level through maximum intensity.
        return quantizeMotorLevel(MIN_MOTOR_LEVEL + (MAX_MOTOR_LEVEL - MIN_MOTOR_LEVEL) * scale);
    }

    private void read(File file) {
        try (InputStream stream = Files.newInputStream(file.toPath())) {
            TypedXmlPullParser parser = Xml.resolvePullParser(stream);
            XmlUtils.beginDocument(parser, "vibration_effect_map");
            SparseArray<Waveform> entries = new SparseArray<>();
            int rootDepth = parser.getDepth();
            while (XmlUtils.nextElementWithin(parser, rootDepth)) {
                if ("effect".equals(parser.getName())) {
                    int key = getEffectKey(parser);
                    int id = parser.getAttributeInt(null, "waveform_id", -1);
                    int duration = parser.getAttributeInt(null, "duration", -1);
                    String type = parser.getAttributeValue(null, "type");
                    if (key != -1 && id > 0 && duration > 0
                            && ("RAM".equals(type) || "RTP".equals(type))) {
                        entries.put(key, new Waveform(id, duration,
                                "RTP".equals(type), false));
                    }
                }
            }
            for (int i = 0; i < entries.size(); i++) {
                mWaveforms.put(entries.keyAt(i), entries.valueAt(i));
            }
        } catch (NoSuchFileException ignored) {
            // Each XML file is optional.
        } catch (IOException | XmlPullParserException e) {
            Slog.w(TAG, "Could not read " + file, e);
        }
    }

    private static int getEffectKey(TypedXmlPullParser parser) {
        String description = parser.getAttributeValue(null, "desc");
        int effectId = parser.getAttributeInt(null, "effect_id", -1);
        return switch (description) {
            case "effect_other_keyboard_weak" -> KEYBOARD_LIGHT;
            case "effect_other_keyboard_medium" -> KEYBOARD_MEDIUM;
            case "effect_other_keyboard_strong" -> KEYBOARD_STRONG;
            case "effect_razer_clicky_press" -> PRIMITIVE_CLICK;
            case null, default -> switch (effectId) {
                case CLICK, HEAVY_CLICK, THUD, DOUBLE_CLICK, POP, TICK, STRONG_GRANULAR,
                        ONEPLUS_TUNE, ONEPLUS_TUNE_RHYTHM, ONEPLUS_NEW_FEELING -> effectId;
                default -> -1;
            };
        };
    }
}
