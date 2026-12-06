/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

/** Входящие v2-сообщения IME/voice: разбор статуса поля и закрытие микрофона. */
public class RemoteTvV2IncomingTest {
    private static final class Events implements RemoteTV.Listener {
        final CountDownLatch shown = new CountDownLatch(1);
        final CountDownLatch voiceStarted = new CountDownLatch(1);
        final CountDownLatch voiceStopped = new CountDownLatch(1);
        final AtomicReference<ImeInfo> info = new AtomicReference<>();

        @Override
        public void onState(RemoteTV.State state, String detail) {
        }

        @Override
        public void onIdentityChanged() {
        }

        @Override
        public void onVoiceStarted() {
            voiceStarted.countDown();
        }

        @Override
        public void onVoiceStopped() {
            voiceStopped.countDown();
        }

        @Override
        public void onVoiceFailed(String reason) {
        }

        @Override
        public void onShowIme(ImeInfo value) {
            info.set(value);
            shown.countDown();
        }
    }

    private static RemoteTvV2 tv(Events events) throws Exception {
        return new RemoteTvV2("127.0.0.1", 6466, "test",
                IdentityStore.generate("test-client"), message -> { }, events);
    }

    @Test
    public void showRequestExposesFieldStatus() throws Exception {
        Events events = new Events();
        RemoteTvV2 tv = tv(events);
        try {
            assertFalse("v2 has no motion", tv.supportsTouchpad());
            byte[] status = new Proto.Writer()
                    .varint(1, 9)          // counter_field
                    .text(2, "hello")      // value
                    .varint(3, 2)          // start
                    .varint(4, 5)          // end
                    .varint(5, 0)
                    .text(6, "Search")     // label
                    .toByteArray();
            byte[] message = new Proto.Writer().bytes(22,
                    new Proto.Writer().bytes(2, status).toByteArray()).toByteArray();
            tv.handle(new Proto.Reader(message));
            assertTrue("onShowIme", events.shown.await(2, TimeUnit.SECONDS));
            ImeInfo info = events.info.get();
            assertNotNull(info);
            assertEquals(2, info.initialSelStart);
            assertEquals(5, info.initialSelEnd);
            assertEquals("Search", info.label);
        } finally {
            tv.close();
        }
    }

    @Test
    public void voiceEndClosesSession() throws Exception {
        Events events = new Events();
        RemoteTvV2 tv = tv(events);
        try {
            // Как после startVoiceSearch: флаг запроса выставлен базовым классом.
            java.lang.reflect.Field requested = RemoteTV.class.getDeclaredField("voiceRequested");
            requested.setAccessible(true);
            requested.setBoolean(tv, true);
            tv.requestVoice(); // защищённый метод; тот же пакет
            // Сервис поднял ассистента и прислал положительный session id — только
            // теперь микрофон считается открытым (до этого payload'ы не шлются).
            byte[] tvBegin = new Proto.Writer().bytes(30, new Proto.Writer()
                    .varint(1, 7).text(2, "com.google.android.katniss").toByteArray()).toByteArray();
            tv.handle(new Proto.Reader(tvBegin));
            assertTrue("voice started", events.voiceStarted.await(2, TimeUnit.SECONDS));
            assertTrue("voice session active", tv.voiceActiveForTest());
            byte[] end = new Proto.Writer().bytes(32,
                    new Proto.Writer().varint(1, 7).toByteArray()).toByteArray();
            tv.handle(new Proto.Reader(end));
            assertTrue("voice stopped", events.voiceStopped.await(2, TimeUnit.SECONDS));
            assertTrue("voice session closed", !tv.voiceActiveForTest());
        } finally {
            tv.close();
        }
    }
}
