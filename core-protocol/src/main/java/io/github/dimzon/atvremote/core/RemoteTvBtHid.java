/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

import io.github.dimzon.atvremote.core.bt.BtHidTransport;
import io.github.dimzon.atvremote.core.bt.BtKeyMap;
import io.github.dimzon.atvremote.core.bt.BtProfile;
import io.github.dimzon.atvremote.core.bt.HidBinding;
import io.github.dimzon.atvremote.core.bt.HidMouse;
import io.github.dimzon.atvremote.core.bt.HidTextEncoder;
import io.github.dimzon.atvremote.core.bt.HidUsages;
import io.github.dimzon.atvremote.core.bt.RfcommVoice;

/**
 * Bluetooth-пульт: телефон регистрируется как HID-устройство (клавиатура + мышь +
 * Consumer Control) и управляет любой целью, принимающей Bluetooth HID: Android TV,
 * Windows, macOS, Linux, iOS/iPadOS и т. п.
 *
 * <p>Голос — Android TV Remote v1 по RFCOMM или ATVV поверх GATT;
 * трекпад работает как свайпы-D-pad (локально в UI)
 * и режим мыши. Ввод текста — HID-клавиатурой (ASCII/US-раскладка).
 */
public final class RemoteTvBtHid extends RemoteTV {
    public static final float DEFAULT_MOUSE_GAIN = 1200f;
    public static final long DEFAULT_TEXT_DELAY_MS = 25L;

    private final String address;
    private final BtProfile profile;
    private final BtHidTransport transport;
    private final ProtocolLog log;
    private RfcommVoice rfcomm;
    private final HidMouse mouse;
    private final long textDelayMs;
    private final float mouseGain;

    private final BtHidTransport.Callback transportCallback = new BtHidTransport.Callback() {
        @Override
        public void onConnected() {
            ready();
        }

        @Override
        public void onDisconnected(String reason) {
            final String detail = reason == null || reason.isEmpty() ? "disconnected" : reason;
            linkLost(detail);
        }

        @Override
        public void onFailed(String reason) {
            final String detail = reason == null || reason.isEmpty() ? "failed" : reason;
            rejected(detail);
        }
    };

    public RemoteTvBtHid(String address, BtProfile profile, BtHidTransport transport,
                         ProtocolLog log, Listener listener) {
        this(address, profile, transport, log, listener,
                DEFAULT_TEXT_DELAY_MS, DEFAULT_MOUSE_GAIN);
    }

    /** Полный конструктор: задержка печати и чувствительность мыши настраиваются в тестах. */
    public RemoteTvBtHid(String address, BtProfile profile, BtHidTransport transport,
                         ProtocolLog log, Listener listener, long textDelayMs,
                         float mouseGain) {
        super(log, listener);
        if (transport == null) {
            throw new IllegalArgumentException("transport == null");
        }
        this.address = address == null ? "" : address;
        this.profile = profile == null ? BtProfile.ANDROID_TV : profile;
        this.transport = transport;
        this.log = log;
        this.textDelayMs = Math.max(0L, textDelayMs);
        this.mouseGain = mouseGain;
        this.mouse = new HidMouse(transport::sendReport);
        this.transport.setVoiceCallback(new BtHidTransport.VoiceCallback() {
            @Override
            public void onVoiceOpened() {
                onThread(() -> {
                    if (rfcomm == null) voiceOpenedOnThread();
                });
            }

            @Override
            public void onVoiceClosed() {
                onThread(() -> {
                    if (rfcomm == null) voiceClosedOnThread();
                });
            }
        });
    }

    public BtProfile profile() {
        return profile;
    }

    // ------------------------------------------------------------------ возможности

    @Override
    public boolean supportsVoice() {
        return transport.supportsVoice();
    }

    @Override
    public boolean supportsVoiceSearch() {
        return false;
    }

    @Override
    public boolean supportsTouchpad() {
        return false;
    }

    @Override
    public boolean supportsText() {
        return true;
    }

    @Override
    public boolean supportsMouse() {
        return true;
    }

    // ------------------------------------------------------------------ соединение

    @Override
    protected void openLink() {
        boolean started;
        try {
            started = transport.connect(address, transportCallback);
        } catch (RuntimeException e) {
            started = false;
        }
        if (!started) {
            rejected("connect failed");
        }
    }

    @Override
    protected void closeLink() {
        closeRfcomm();
        try {
            transport.disconnect();
        } catch (RuntimeException ignored) {
            // транспорт уже мог быть освобождён
        }
    }

    @Override
    protected void runPairing(PinSupplier code) {
        throw new UnsupportedOperationException("BT pairing is done in system settings");
    }

    @Override
    protected void linkActive(boolean active) {
        // Соединение HID живёт, пока жив сервис: не рвём и не переподнимаем при уходе с экрана.
    }

    // ------------------------------------------------------------------ клавиши

    @Override
    protected void sendKey(int action, int keyCode) {
        HidBinding binding = BtKeyMap.mapKeyCode(keyCode, profile);
        if (binding == null) {
            return;
        }
        byte[] report = action == ACTION_DOWN ? binding.down() : binding.up();
        transport.sendReport(binding.reportId(), report);
    }

    @Override
    protected void sendMotion(int action, int[] pointerIds, Touch... touches) {
        // supportsTouchpad() == false: UI сам превращает жесты в клавиши/мышь.
    }

    // ------------------------------------------------------------------ мышь

    @Override
    protected void sendMouseMove(float dx, float dy) {
        mouse.move(dx * mouseGain, dy * mouseGain);
    }

    @Override
    protected void sendMouseClick() {
        mouse.clickLeft();
    }

    @Override
    protected void sendMouseWheel(int steps) {
        mouse.wheel(steps);
    }

    // ------------------------------------------------------------------ текст

    @Override
    protected void sendCommitText(String text, int newCursorPosition) {
        for (HidBinding binding : HidTextEncoder.encode(text)) {
            if (!transport.sendReport(binding.reportId(), binding.down())) {
                return;
            }
            sleep(textDelayMs);
            transport.sendReport(binding.reportId(), binding.up());
            sleep(textDelayMs);
        }
    }

    @Override
    protected void sendSetComposingText(String text, int newCursorPosition) {
        // Локального composing на цели нет: печатаем только по явному commitText.
    }

    @Override
    protected void sendEditorAction(int action) {
        HidBinding enter = HidBinding.keyboard(HidUsages.KEY_ENTER);
        if (!transport.sendReport(enter.reportId(), enter.down())) {
            return;
        }
        sleep(textDelayMs);
        transport.sendReport(enter.reportId(), enter.up());
    }

    @Override
    protected void sendDeleteSurroundingText(int beforeLength, int afterLength) {
        HidBinding backspace = HidBinding.keyboard(HidUsages.KEY_BACKSPACE);
        for (int i = 0; i < beforeLength; i++) {
            if (!transport.sendReport(backspace.reportId(), backspace.down())) {
                return;
            }
            sleep(textDelayMs);
            transport.sendReport(backspace.reportId(), backspace.up());
            sleep(textDelayMs);
        }
        HidBinding delete = HidBinding.keyboard(HidUsages.KEY_DELETE);
        for (int i = 0; i < afterLength; i++) {
            if (!transport.sendReport(delete.reportId(), delete.down())) {
                return;
            }
            sleep(textDelayMs);
            transport.sendReport(delete.reportId(), delete.up());
            sleep(textDelayMs);
        }
    }

    @Override
    protected void sendFinishComposingText() {
    }

    // ------------------------------------------------------------------ голос

    @Override
    protected void requestVoice() {
        if (rfcomm != null) return;
        RfcommVoice.Socket socket = transport.voiceSocket();
        if (socket == null) {
            requestAtvv();
            return;
        }
        // В отличие от GATT, у RFCOMM после смены процесса нет старых подписок на ТВ.
        class Request implements RfcommVoice.Listener {
            final RfcommVoice channel = new RfcommVoice(socket, this, log);
            boolean started;

            @Override public void opened() {
                onThread(() -> {
                    if (rfcomm != channel) return;
                    started = true;
                    voiceOpenedOnThread();
                });
            }

            @Override public void ended(boolean requested) {
                onThread(() -> {
                    if (rfcomm != channel) return;
                    rfcomm = null;
                    if (started) voiceClosedOnThread();
                    else if (requested) voiceFailedOnThread("RFCOMM microphone unavailable");
                    else requestAtvv(); // Старый сервер отсутствует: ещё не запускали ассистента.
                });
            }
        }
        rfcomm = new Request().channel;
        rfcomm.start();
    }

    private void requestAtvv() {
        if (!transport.requestVoice()) {
            voiceFailedOnThread("voice request failed");
        }
    }

    @Override
    protected void sendVoiceOnLink(byte[] pcm) {
        if (rfcomm != null) rfcomm.write(pcm);
        else transport.sendVoicePcm(pcm);
    }

    @Override
    protected void cancelVoiceRequest() {
        endVoice();
    }

    @Override
    protected void endVoice() {
        if (rfcomm != null) closeRfcomm();
        else transport.finishVoice();
    }

    private void closeRfcomm() {
        RfcommVoice old = rfcomm;
        rfcomm = null;
        if (old != null) old.finish();
    }

    private static void sleep(long millis) {
        if (millis <= 0L) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
