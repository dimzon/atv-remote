/*
 * ATV Remote — собственный пульт для старого протокола Android TV Remote.
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ir;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;

/** Базовая панель: сама является View и реализует IrConfigUi. */
public abstract class IrConfigPanel extends LinearLayout implements IrConfigUi {
    protected final IrConfigHost host;

    protected IrConfigPanel(Context context, IrConfigHost host) {
        super(context);
        this.host = host;
        setOrientation(VERTICAL);
    }

    @Override
    public View view() {
        return this;
    }

    @Override
    public boolean isBusy() {
        return false;
    }

    @Override
    public void close() {
    }
}
