package dev.atvremote.inputlog;

import android.accessibilityservice.AccessibilityService;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityEvent;

/**
 * Ловит клавиши на уровне системы (AccessibilityService.onKeyEvent, canRequestFilterKeyEvents)
 * и пишет их в общий лог. Ключи НЕ перехватываем (return false).
 * Внимание: на ряде прошивок (проверено на Ugoos X3/Android 9) инъекции `input keyevent`
 * до onKeyEvent не доходят — для замеров через ADB держим в фокусе MainActivity (src=act).
 * Аппаратный пульт бокса сюда попадать должен.
 */
public final class KeyLogService extends AccessibilityService {

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        InputLog.marker(this, "START");
    }

    @Override
    public boolean onKeyEvent(KeyEvent event) {
        InputLog.key(this, "svc", event);
        return false;
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // события окон не логируем (шум); нужны только клавиши
    }

    @Override
    public void onInterrupt() {
        InputLog.marker(this, "INTERRUPT");
    }

    @Override
    public void onDestroy() {
        InputLog.marker(this, "STOP");
        super.onDestroy();
    }
}
