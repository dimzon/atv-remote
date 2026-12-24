/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

/** Bundled canonical button keys for the "well-known button" picker. */
final class IrButtonKeys {
    static final String[] KEYS = {
            "power", "power_on", "power_off", "input", "source", "mute",
            "vol_up", "vol_down", "ch_up", "ch_down", "ch_prev", "last",
            "up", "down", "left", "right", "ok", "back", "exit", "home",
            "menu", "info", "guide", "favorite", "settings", "tools",
            "play", "pause", "play_pause", "stop", "rew", "ff",
            "prev", "next", "record", "eject", "freeze", "slow",
            "red", "green", "yellow", "blue",
            "0", "1", "2", "3", "4", "5", "6", "7", "8", "9",
            "subtitle", "teletext", "audio", "aspect", "sleep",
            "picture", "sound", "zoom", "text", "pip", "swap",
            "mouse", "mode", "netflix", "youtube", "prime_video",
            "hdmi1", "hdmi2", "hdmi3", "hdmi4", "tv", "av", "usb",
            "repeat", "random", "eq", "timer", "clock", "display",
            "brightness", "contrast", "color", "volume", "channel"
    };

    private IrButtonKeys() {
    }
}
