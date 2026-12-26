/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ui;

import android.content.Context;
import android.text.InputFilter;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import io.github.dimzon.atvremote.R;
import io.github.dimzon.atvremote.adb.AdbMdnsDiscovery;

/**
 * Переиспользуемый блок сопряжения ADB wireless debugging:
 * - 6-значное поле кода;
 * - поле pairing-порта (подставляется из кэша mDNS {@code _adb-tls-pairing._tcp} или вводится вручную).
 *
 * <p>Используется в мастере добавления ТВ (AddTvActivity), панели сопряжения на экране
 * пульта (RemoteActivity) и в драйвере ИК-излучателя «телефон с ИК по ADB».
 */
public final class AdbPairingExtras {
    private AdbPairingExtras() {
    }

    /** Вставить поле pairing-порта перед указанным полем ввода кода. */
    public static EditText attachPortField(LinearLayout parent, EditText beforeField, int topMarginDp) {
        Context c = parent.getContext();
        float density = c.getResources().getDisplayMetrics().density;
        EditText field = new EditText(c);
        field.setInputType(InputType.TYPE_CLASS_NUMBER);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(5)});
        field.setHint(R.string.adb_tls_pair_port_hint);
        field.setTextSize(16f);
        field.setSingleLine(true);
        field.setTextColor(c.getColor(R.color.color_text_primary));
        field.setHintTextColor(c.getColor(R.color.color_text_secondary));
        field.setBackgroundResource(R.drawable.glass_outline_rect);
        int pad = Math.round(12 * density);
        field.setPadding(pad, pad, pad, pad);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Math.round(topMarginDp * density);
        int index = beforeField != null ? parent.indexOfChild(beforeField) : parent.getChildCount();
        if (index < 0) {
            index = parent.getChildCount();
        }
        parent.addView(field, index, lp);
        return field;
    }

    /** Настроить PIN-поле под 6-значный ADB-код или вернуть прежний 4-символьный режим. */
    public static void configurePinField(EditText pinField, boolean tls) {
        if (tls) {
            pinField.setInputType(InputType.TYPE_CLASS_NUMBER);
            pinField.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
            pinField.setHint(R.string.pin_hint_adb_tls);
        } else {
            pinField.setInputType(InputType.TYPE_CLASS_TEXT
                    | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                    | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
            pinField.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4)});
            pinField.setHint(R.string.pairing_hint);
        }
    }

    /** Автоподстановка pairing-порта: кэш mDNS по host, иначе любой открытый pairing-порт. */
    public static void fillPairingPortIfEmpty(EditText portField, String host) {
        if (portField == null || !portField.getText().toString().trim().isEmpty()) {
            return;
        }
        int port = AdbMdnsDiscovery.findPairingPort(host);
        if (port > 0) {
            portField.setText(String.valueOf(port));
        }
    }

    /** Разобрать порт из поля (0 — не введён или неверный). */
    public static int readPort(EditText portField) {
        if (portField == null) {
            return 0;
        }
        try {
            int p = Integer.parseInt(portField.getText().toString().trim());
            return p > 0 && p <= 65535 ? p : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Текст подсказки по сопряжению ADB (classic vs wireless). */
    public static int hintRes(boolean tls) {
        return tls ? R.string.adb_tls_pair_hint : R.string.pair_wait_adb;
    }
}
