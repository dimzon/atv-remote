/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core.bt;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import io.github.dimzon.atvremote.core.RemoteKey;
import org.junit.Test;

/** Маппинг семантических клавиш в HID для обоих профилей. */
public class BtKeyMapTest {

    @Test
    public void androidTvProfileUsesConsumerNavigation() {
        assertBinding(BtKeyMap.map(RemoteKey.DPAD_UP, BtProfile.ANDROID_TV),
                HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_UP);
        assertBinding(BtKeyMap.map(RemoteKey.DPAD_DOWN, BtProfile.ANDROID_TV),
                HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_DOWN);
        assertBinding(BtKeyMap.map(RemoteKey.DPAD_LEFT, BtProfile.ANDROID_TV),
                HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_LEFT);
        assertBinding(BtKeyMap.map(RemoteKey.DPAD_RIGHT, BtProfile.ANDROID_TV),
                HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_RIGHT);
        assertBinding(BtKeyMap.map(RemoteKey.DPAD_CENTER, BtProfile.ANDROID_TV),
                HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_PICK);
        assertBinding(BtKeyMap.map(RemoteKey.BACK, BtProfile.ANDROID_TV),
                HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_AC_BACK);
        assertBinding(BtKeyMap.map(RemoteKey.HOME, BtProfile.ANDROID_TV),
                HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_AC_HOME);
        assertBinding(BtKeyMap.map(RemoteKey.MENU, BtProfile.ANDROID_TV),
                HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_MENU);
    }

    @Test
    public void universalProfileUsesKeyboardNavigation() {
        assertKeyboard(BtKeyMap.map(RemoteKey.DPAD_UP, BtProfile.UNIVERSAL), 0, HidUsages.KEY_UP);
        assertKeyboard(BtKeyMap.map(RemoteKey.DPAD_DOWN, BtProfile.UNIVERSAL), 0, HidUsages.KEY_DOWN);
        assertKeyboard(BtKeyMap.map(RemoteKey.DPAD_LEFT, BtProfile.UNIVERSAL), 0, HidUsages.KEY_LEFT);
        assertKeyboard(BtKeyMap.map(RemoteKey.DPAD_RIGHT, BtProfile.UNIVERSAL), 0, HidUsages.KEY_RIGHT);
        assertKeyboard(BtKeyMap.map(RemoteKey.DPAD_CENTER, BtProfile.UNIVERSAL), 0, HidUsages.KEY_ENTER);
        assertKeyboard(BtKeyMap.map(RemoteKey.BACK, BtProfile.UNIVERSAL), 0, HidUsages.KEY_ESCAPE);
        assertKeyboard(BtKeyMap.map(RemoteKey.HOME, BtProfile.UNIVERSAL), 0, HidUsages.KEY_HOME);
        assertKeyboard(BtKeyMap.map(RemoteKey.MENU, BtProfile.UNIVERSAL), 0, HidUsages.KEY_APPLICATION);
        assertKeyboard(BtKeyMap.map(RemoteKey.ENTER, BtProfile.UNIVERSAL), 0, HidUsages.KEY_ENTER);
    }

    @Test
    public void mediaVolumeAndNumbersAreSameInBothProfiles() {
        for (BtProfile p : BtProfile.values()) {
            assertBinding(BtKeyMap.map(RemoteKey.POWER, p),
                    HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_POWER);
            assertBinding(BtKeyMap.map(RemoteKey.VOLUME_UP, p),
                    HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_VOLUME_UP);
            assertBinding(BtKeyMap.map(RemoteKey.VOLUME_DOWN, p),
                    HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_VOLUME_DOWN);
            assertBinding(BtKeyMap.map(RemoteKey.MUTE, p),
                    HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_MUTE);
            assertBinding(BtKeyMap.map(RemoteKey.MEDIA_PLAY_PAUSE, p),
                    HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_PLAY_PAUSE);
            assertBinding(BtKeyMap.map(RemoteKey.MEDIA_PLAY, p),
                    HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_PLAY);
            assertBinding(BtKeyMap.map(RemoteKey.MEDIA_PAUSE, p),
                    HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_PAUSE);
            assertBinding(BtKeyMap.map(RemoteKey.MEDIA_STOP, p),
                    HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_STOP);
            assertBinding(BtKeyMap.map(RemoteKey.MEDIA_NEXT, p),
                    HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_NEXT);
            assertBinding(BtKeyMap.map(RemoteKey.MEDIA_PREVIOUS, p),
                    HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_PREVIOUS);
            assertBinding(BtKeyMap.map(RemoteKey.MEDIA_REWIND, p),
                    HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_REWIND);
            assertBinding(BtKeyMap.map(RemoteKey.MEDIA_FAST_FORWARD, p),
                    HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_FAST_FORWARD);
            assertBinding(BtKeyMap.map(RemoteKey.CHANNEL_UP, p),
                    HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_CHANNEL_UP);
            assertBinding(BtKeyMap.map(RemoteKey.CHANNEL_DOWN, p),
                    HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_CHANNEL_DOWN);
            assertBinding(BtKeyMap.map(RemoteKey.SEARCH, p),
                    HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_AC_SEARCH);
            assertBinding(BtKeyMap.map(RemoteKey.ASSIST, p),
                    HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_VOICE_COMMAND);
            assertKeyboard(BtKeyMap.map(RemoteKey.BACKSPACE, p), 0, HidUsages.KEY_BACKSPACE);
            assertKeyboard(BtKeyMap.map(RemoteKey.ESCAPE, p), 0, HidUsages.KEY_ESCAPE);
            assertKeyboard(BtKeyMap.map(RemoteKey.FORWARD_DELETE, p), 0, HidUsages.KEY_DELETE);
            assertKeyboard(BtKeyMap.map(RemoteKey.MOVE_HOME, p), 0, HidUsages.KEY_HOME);
            assertKeyboard(BtKeyMap.map(RemoteKey.MOVE_END, p), 0, HidUsages.KEY_END);
            assertKeyboard(BtKeyMap.map(RemoteKey.PAGE_UP, p), 0, HidUsages.KEY_PAGE_UP);
            assertKeyboard(BtKeyMap.map(RemoteKey.PAGE_DOWN, p), 0, HidUsages.KEY_PAGE_DOWN);
            assertKeyboard(BtKeyMap.map(RemoteKey.NUM_0, p), 0, HidUsages.KEY_0);
            assertKeyboard(BtKeyMap.map(RemoteKey.NUM_1, p), 0, HidUsages.KEY_1);
            assertKeyboard(BtKeyMap.map(RemoteKey.NUM_5, p), 0, HidUsages.KEY_5);
            assertKeyboard(BtKeyMap.map(RemoteKey.NUM_9, p), 0, HidUsages.KEY_9);
        }
    }

    @Test
    public void unmappedKeysReturnNull() {
        assertNull(BtKeyMap.map(null, BtProfile.ANDROID_TV));
        assertNull(BtKeyMap.map(RemoteKey.GUIDE, BtProfile.ANDROID_TV));
        assertNull(BtKeyMap.map(RemoteKey.INFO, BtProfile.UNIVERSAL));
        assertNull(BtKeyMap.map(RemoteKey.SETTINGS, BtProfile.UNIVERSAL));
        assertNull(BtKeyMap.map(RemoteKey.TV_INPUT, BtProfile.UNIVERSAL));
    }

    @Test
    public void mapKeyCodeFindsSemanticKey() {
        HidBinding binding = BtKeyMap.mapKeyCode(RemoteKey.VOLUME_UP.androidCode, BtProfile.UNIVERSAL);
        assertNotNull(binding);
        assertBinding(binding, HidReportMap.REPORT_ID_CONSUMER, HidUsages.CONSUMER_VOLUME_UP);
        assertNull(BtKeyMap.mapKeyCode(999_999, BtProfile.UNIVERSAL));
    }

    @Test
    public void nullProfileFallsBackToAndroidTv() {
        assertEquals(HidReportMap.REPORT_ID_CONSUMER,
                BtKeyMap.map(RemoteKey.DPAD_UP, null).reportId());
    }

    @Test
    public void profileParsing() {
        assertEquals(BtProfile.ANDROID_TV, BtProfile.fromId("android_tv"));
        assertEquals(BtProfile.UNIVERSAL, BtProfile.fromId("universal"));
        assertEquals(BtProfile.ANDROID_TV, BtProfile.fromId("unknown"));
        assertEquals(BtProfile.ANDROID_TV, BtProfile.fromId(null));
    }

    private static void assertBinding(HidBinding binding, int reportId, int usage) {
        assertNotNull(binding);
        assertEquals(reportId, binding.reportId());
        assertArrayEquals(HidEncoder.consumer(usage), binding.down());
        assertArrayEquals(new byte[]{0x00, 0x00}, binding.up());
    }

    private static void assertKeyboard(HidBinding binding, int modifier, int usage) {
        assertNotNull(binding);
        assertEquals(HidReportMap.REPORT_ID_KEYBOARD, binding.reportId());
        assertArrayEquals(HidEncoder.keyboard(modifier, usage), binding.down());
        assertArrayEquals(new byte[]{0x00, 0x00}, binding.up());
    }
}
