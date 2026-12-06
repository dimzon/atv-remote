/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

/**
 * Доставка PIN в сессию сопряжения через ядро ({@link RemoteTV#submitPairingPin} →
 * {@link RemoteTV#awaitPairingPin}). Регрессия: сервис держал latch отдельно от живой
 * Polo-сессии — после перезапуска сессии кнопка «Сопрячь» молча не отправляла секрет
 * (на проводе не было Polo type=40). Теперь кодом владеет ядро, без латчей.
 */
public class PairingPinHandoffTest {
    /** Минимальный наследник: состояние и PIN-механика ядра без реального канала. */
    private static RemoteTV stub() {
        ProtocolLog log = message -> { };
        return new RemoteTV(log, new RemoteTV.Listener() {
            @Override public void onState(RemoteTV.State state, String detail) { }
            @Override public void onIdentityChanged() { }
            @Override public void onVoiceStarted() { }
            @Override public void onVoiceStopped() { }
            @Override public void onVoiceFailed(String reason) { }
        }) {
            @Override protected void openLink() { }
            @Override protected void closeLink() { }
            @Override protected void runPairing(PinSupplier code) { }
            @Override protected void sendKey(int action, int keyCode) { }
            @Override protected void sendMotion(int action, int[] pointerIds, Touch... touches) { }
            @Override protected void sendCommitText(String text, int newCursorPosition) { }
            @Override protected void sendSetComposingText(String text, int newCursorPosition) { }
            @Override protected void sendEditorAction(int action) { }
            @Override protected void sendDeleteSurroundingText(int beforeLength, int afterLength) { }
            @Override protected void sendFinishComposingText() { }
            @Override protected void requestVoice() { }
            @Override protected void sendVoiceOnLink(byte[] pcm) { }
            @Override protected void endVoice() { }
            @Override protected void linkActive(boolean active) { }
        };
    }

    @Test
    public void submitBeforeAwaitIsDeliveredToFirstAwaiter() throws Exception {
        RemoteTV tv = stub();
        tv.submitPairingPin("AB12"); // пользователь успел ввести код до старта сессии
        assertEquals("AB12", tv.awaitPairingPin(1000));
    }

    @Test
    public void submitAfterAwaitStartsIsDeliveredAndPinIsConsumedOnce() throws Exception {
        RemoteTV tv = stub();
        AtomicInteger delivered = new AtomicInteger();
        long start = System.currentTimeMillis();
        Thread awaiter = new Thread(() -> {
            String pin = tv.awaitPairingPin(5000);
            if (pin != null) {
                delivered.addAndGet(1);
            }
        });
        awaiter.start();
        Thread.sleep(200); // await уже ждёт
        tv.submitPairingPin("C3D4");
        awaiter.join(5000);
        assertTrue("PIN должен дойти в ждущую сессию", delivered.get() >= 1);
        assertTrue("ожидание не должно упираться в таймаут", System.currentTimeMillis() - start < 5000);
        // Код одноразовый: следующий await его не получит и упрётся в таймаут.
        long t2 = System.currentTimeMillis();
        assertNull(tv.awaitPairingPin(400));
        assertTrue(System.currentTimeMillis() - t2 >= 350);
    }

    @Test
    public void startPairingResetsStalePin() throws Exception {
        RemoteTV tv = stub();
        tv.submitPairingPin("FFFF"); // код от прошлого диалога
        tv.startPairing(() -> null); // новая сессия: старый код недействителен
        Thread.sleep(300); // startPairing выполняет body в своём потоке
        // Поле очищено: awaiter не увидит FFFF и дождётся нового кода.
        Thread awaiter = new Thread(() -> tv.awaitPairingPin(600));
        awaiter.start();
        Thread.sleep(150);
        tv.submitPairingPin("1234");
        awaiter.join(1500); // не падаем: проверяем лишь отсутствие stale-кода ниже
        long t = System.currentTimeMillis();
        assertNull(tv.awaitPairingPin(300)); // FFFF не вернулся из поля
        assertTrue(System.currentTimeMillis() - t >= 250);
    }
}
