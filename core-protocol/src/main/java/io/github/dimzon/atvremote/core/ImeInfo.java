/*
 * ATV Remote — собственный пульт для ТВ-боксов Android TV.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.core;

/**
 * Снимок поля ввода на ТВ из SHOWIME — протокол-нейтральный аналог android.view.inputmethod.
 * EditorInfo. Поля в точности с провода; null — поля без значения (не пришли или пустые).
 */
public final class ImeInfo {
    public final int inputType;
    public final int imeOptions;
    public final int actionId;
    public final int initialSelStart;
    public final int initialSelEnd;
    public final int initialCapsMode;
    public final int fieldId;
    /** true — ТВ просит начать ввод заново (restart). */
    public final boolean restart;
    public final String privateImeOptions;
    public final String actionLabel;
    public final String hintText;
    public final String label;
    public final String packageName;
    public final String fieldName;

    public ImeInfo(int inputType, int imeOptions, int actionId, int initialSelStart,
                   int initialSelEnd, int initialCapsMode, int fieldId, boolean restart,
                   String privateImeOptions, String actionLabel, String hintText, String label,
                   String packageName, String fieldName) {
        this.inputType = inputType;
        this.imeOptions = imeOptions;
        this.actionId = actionId;
        this.initialSelStart = initialSelStart;
        this.initialSelEnd = initialSelEnd;
        this.initialCapsMode = initialCapsMode;
        this.fieldId = fieldId;
        this.restart = restart;
        this.privateImeOptions = privateImeOptions;
        this.actionLabel = actionLabel;
        this.hintText = hintText;
        this.label = label;
        this.packageName = packageName;
        this.fieldName = fieldName;
    }

    @Override
    public String toString() {
        return "ImeInfo{inputType=" + inputType + " imeOptions=" + imeOptions
                + " actionId=" + actionId + " hint=" + hintText + " package=" + packageName
                + " field=" + fieldName + " restart=" + restart + "}";
    }
}
