/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

import io.github.dimzon.atvremote.core.RemoteKey;

/** Семантическая клавиша пульта → HID-репорт для выбранного профиля цели. */
public final class BtKeyMap {
    private BtKeyMap() {
    }

    public static HidBinding map(RemoteKey key, BtProfile profile) {
        if (key == null) {
            return null;
        }
        BtProfile p = profile == null ? BtProfile.ANDROID_TV : profile;
        switch (key) {
            case DPAD_UP:
                return p == BtProfile.ANDROID_TV
                        ? HidBinding.consumer(HidUsages.CONSUMER_UP)
                        : HidBinding.keyboard(HidUsages.KEY_UP);
            case DPAD_DOWN:
                return p == BtProfile.ANDROID_TV
                        ? HidBinding.consumer(HidUsages.CONSUMER_DOWN)
                        : HidBinding.keyboard(HidUsages.KEY_DOWN);
            case DPAD_LEFT:
                return p == BtProfile.ANDROID_TV
                        ? HidBinding.consumer(HidUsages.CONSUMER_LEFT)
                        : HidBinding.keyboard(HidUsages.KEY_LEFT);
            case DPAD_RIGHT:
                return p == BtProfile.ANDROID_TV
                        ? HidBinding.consumer(HidUsages.CONSUMER_RIGHT)
                        : HidBinding.keyboard(HidUsages.KEY_RIGHT);
            case DPAD_CENTER:
                return p == BtProfile.ANDROID_TV
                        ? HidBinding.consumer(HidUsages.CONSUMER_PICK)
                        : HidBinding.keyboard(HidUsages.KEY_ENTER);
            case ENTER:
                return HidBinding.keyboard(HidUsages.KEY_ENTER);
            case BACK:
                return p == BtProfile.ANDROID_TV
                        ? HidBinding.consumer(HidUsages.CONSUMER_AC_BACK)
                        : HidBinding.keyboard(HidUsages.KEY_ESCAPE);
            case HOME:
                return p == BtProfile.ANDROID_TV
                        ? HidBinding.consumer(HidUsages.CONSUMER_AC_HOME)
                        : HidBinding.keyboard(HidUsages.KEY_HOME);
            case MENU:
                return p == BtProfile.ANDROID_TV
                        ? HidBinding.consumer(HidUsages.CONSUMER_MENU)
                        : HidBinding.keyboard(HidUsages.KEY_APPLICATION);
            case SEARCH:
                return HidBinding.consumer(HidUsages.CONSUMER_AC_SEARCH);
            case ASSIST:
                return HidBinding.consumer(HidUsages.CONSUMER_VOICE_COMMAND);
            case POWER:
                return HidBinding.consumer(HidUsages.CONSUMER_POWER);
            case VOLUME_UP:
                return HidBinding.consumer(HidUsages.CONSUMER_VOLUME_UP);
            case VOLUME_DOWN:
                return HidBinding.consumer(HidUsages.CONSUMER_VOLUME_DOWN);
            case MUTE:
                return HidBinding.consumer(HidUsages.CONSUMER_MUTE);
            case MEDIA_PLAY_PAUSE:
                return HidBinding.consumer(HidUsages.CONSUMER_PLAY_PAUSE);
            case MEDIA_PLAY:
                return HidBinding.consumer(HidUsages.CONSUMER_PLAY);
            case MEDIA_PAUSE:
                return HidBinding.consumer(HidUsages.CONSUMER_PAUSE);
            case MEDIA_STOP:
                return HidBinding.consumer(HidUsages.CONSUMER_STOP);
            case MEDIA_NEXT:
                return HidBinding.consumer(HidUsages.CONSUMER_NEXT);
            case MEDIA_PREVIOUS:
                return HidBinding.consumer(HidUsages.CONSUMER_PREVIOUS);
            case MEDIA_REWIND:
                return HidBinding.consumer(HidUsages.CONSUMER_REWIND);
            case MEDIA_FAST_FORWARD:
                return HidBinding.consumer(HidUsages.CONSUMER_FAST_FORWARD);
            case CHANNEL_UP:
                return HidBinding.consumer(HidUsages.CONSUMER_CHANNEL_UP);
            case CHANNEL_DOWN:
                return HidBinding.consumer(HidUsages.CONSUMER_CHANNEL_DOWN);
            case BACKSPACE:
                return HidBinding.keyboard(HidUsages.KEY_BACKSPACE);
            case ESCAPE:
                return HidBinding.keyboard(HidUsages.KEY_ESCAPE);
            case FORWARD_DELETE:
                return HidBinding.keyboard(HidUsages.KEY_DELETE);
            case MOVE_HOME:
                return HidBinding.keyboard(HidUsages.KEY_HOME);
            case MOVE_END:
                return HidBinding.keyboard(HidUsages.KEY_END);
            case PAGE_UP:
                return HidBinding.keyboard(HidUsages.KEY_PAGE_UP);
            case PAGE_DOWN:
                return HidBinding.keyboard(HidUsages.KEY_PAGE_DOWN);
            case NUM_0:
                return HidBinding.keyboard(HidUsages.KEY_0);
            case NUM_1:
                return HidBinding.keyboard(HidUsages.KEY_1);
            case NUM_2:
                return HidBinding.keyboard(HidUsages.KEY_2);
            case NUM_3:
                return HidBinding.keyboard(HidUsages.KEY_3);
            case NUM_4:
                return HidBinding.keyboard(HidUsages.KEY_4);
            case NUM_5:
                return HidBinding.keyboard(HidUsages.KEY_5);
            case NUM_6:
                return HidBinding.keyboard(HidUsages.KEY_6);
            case NUM_7:
                return HidBinding.keyboard(HidUsages.KEY_7);
            case NUM_8:
                return HidBinding.keyboard(HidUsages.KEY_8);
            case NUM_9:
                return HidBinding.keyboard(HidUsages.KEY_9);
            default:
                // GUIDE/INFO/SETTINGS/TV_INPUT не имеют универсального HID-эквивалента.
                return null;
        }
    }

    public static HidBinding mapKeyCode(int keyCode, BtProfile profile) {
        return map(RemoteKey.fromAndroidCode(keyCode), profile);
    }
}
