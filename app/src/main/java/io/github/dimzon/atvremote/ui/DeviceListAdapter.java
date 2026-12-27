/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote.ui;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.TextView;
import io.github.dimzon.atvremote.Device;
import io.github.dimzon.atvremote.IrRemoteStore;
import io.github.dimzon.atvremote.ProtocolIcon;
import io.github.dimzon.atvremote.ProtocolNames;
import io.github.dimzon.atvremote.R;
import java.util.List;

/** Multi-type адаптер экрана «Устройства»: секции, строки ТВ/ИК, пустые подсказки. */
public final class DeviceListAdapter extends BaseAdapter {
    public interface Listener {
        void onDeviceClick(Device device);

        void onIrClick(IrRemoteStore.Summary summary);

        void onDeviceMenu(Device device);

        void onIrMenu(IrRemoteStore.Summary summary);

        void onTvSectionAction();

        void onIrSectionAction();

        void onTvEmptyClick();

        void onIrEmptyClick();

        void onEmitterChipClick();
    }

    public static final class Section {
        public final boolean ir;

        public Section(boolean ir) {
            this.ir = ir;
        }
    }

    public static final class EmptyRow {
        public static final int TV = 0;
        public static final int IR = 1;
        public static final int RESULT = 2;
        public final int kind;

        public EmptyRow(int kind) {
            this.kind = kind;
        }
    }

    private static final int TYPE_SECTION = 0;
    private static final int TYPE_DEVICE = 1;
    private static final int TYPE_IR = 2;
    private static final int TYPE_EMPTY = 3;

    private final Context context;
    private final LayoutInflater inflater;
    private final List<Object> rows;
    private final Listener listener;
    private boolean scanning;
    private String currentKey;
    private String emitterLabel;

    public DeviceListAdapter(Context context, List<Object> rows, Listener listener) {
        this.context = context;
        this.inflater = LayoutInflater.from(context);
        this.rows = rows;
        this.listener = listener;
    }

    public void setScanning(boolean value) {
        scanning = value;
    }

    public void setCurrentKey(String value) {
        currentKey = value;
    }

    public void setEmitterLabel(String value) {
        emitterLabel = value;
    }

    @Override
    public int getCount() {
        return rows.size();
    }

    @Override
    public Object getItem(int position) {
        return rows.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public int getViewTypeCount() {
        return 4;
    }

    @Override
    public int getItemViewType(int position) {
        Object item = rows.get(position);
        if (item instanceof Section) {
            return TYPE_SECTION;
        }
        if (item instanceof Device) {
            return TYPE_DEVICE;
        }
        if (item instanceof IrRemoteStore.Summary) {
            return TYPE_IR;
        }
        return TYPE_EMPTY;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        Object item = rows.get(position);
        if (item instanceof Section) {
            View view = convertView != null ? convertView
                    : inflater.inflate(R.layout.item_section_header, parent, false);
            bindSection(view, (Section) item);
            return view;
        }
        if (item instanceof Device) {
            View view = convertView != null ? convertView
                    : inflater.inflate(R.layout.item_device_row, parent, false);
            bindDevice(view, (Device) item);
            return view;
        }
        if (item instanceof IrRemoteStore.Summary) {
            View view = convertView != null ? convertView
                    : inflater.inflate(R.layout.item_device_row, parent, false);
            bindIr(view, (IrRemoteStore.Summary) item);
            return view;
        }
        View view = convertView != null ? convertView
                : inflater.inflate(R.layout.item_empty_hint, parent, false);
        bindEmpty(view, (EmptyRow) item);
        FontMode.applyToView(context, view);
        return view;
    }

    private void bindSection(View view, Section section) {
        TextView title = view.findViewById(R.id.section_title);
        TextView action = view.findViewById(R.id.section_action);
        TextView chip = view.findViewById(R.id.section_emitter_chip);
        title.setText(section.ir ? R.string.section_ir : R.string.section_tv);
        action.setText(section.ir ? R.string.section_add
                : (scanning ? R.string.stop : R.string.scan_network));
        action.setOnClickListener(v -> {
            if (listener == null) {
                return;
            }
            if (section.ir) {
                listener.onIrSectionAction();
            } else {
                listener.onTvSectionAction();
            }
        });
        if (chip != null) {
            if (section.ir && emitterLabel != null && !emitterLabel.isEmpty()) {
                chip.setVisibility(View.VISIBLE);
                chip.setText(emitterLabel);
                chip.setOnClickListener(v -> {
                    if (listener != null) {
                        listener.onEmitterChipClick();
                    }
                });
            } else {
                chip.setVisibility(View.GONE);
                chip.setOnClickListener(null);
            }
        }
    }

    private void bindDevice(View view, Device device) {
        ((ImageView) view.findViewById(R.id.device_icon))
                .setImageResource(ProtocolIcon.of(device.protocol));
        ((TextView) view.findViewById(R.id.device_name)).setText(device.name);
        boolean current = currentKey != null && currentKey.equals(device.uiKey());
        view.findViewById(R.id.device_badge)
                .setVisibility(current ? View.VISIBLE : View.GONE);
        String subtitle = (device.isBluetooth()
                ? device.host
                : device.host + ":" + device.port) + " · "
                + ProtocolNames.label(device.protocol)
                + (device.paired ? "" : context.getString(R.string.not_paired));
        ((TextView) view.findViewById(R.id.device_subtitle)).setText(subtitle);
        view.setOnClickListener(v -> {
            if (listener != null) {
                listener.onDeviceClick(device);
            }
        });
        view.setOnLongClickListener(v -> {
            if (listener != null) {
                listener.onDeviceMenu(device);
            }
            return true;
        });
        ImageButton menu = view.findViewById(R.id.device_menu);
        menu.setOnClickListener(v -> {
            if (listener != null) {
                listener.onDeviceMenu(device);
            }
        });
    }

    private void bindIr(View view, IrRemoteStore.Summary summary) {
        ((ImageView) view.findViewById(R.id.device_icon))
                .setImageResource(R.drawable.ic_power);
        ((TextView) view.findViewById(R.id.device_name)).setText(summary.name);
        view.findViewById(R.id.device_badge).setVisibility(View.GONE);
        String subtitle = context.getString(R.string.ir_badge) + " · " + summary.deviceType;
        if (summary.catalogRemoteId > 0) {
            subtitle += " · " + context.getString(R.string.ir_remote_id, summary.catalogRemoteId);
        }
        ((TextView) view.findViewById(R.id.device_subtitle)).setText(subtitle);
        view.setOnClickListener(v -> {
            if (listener != null) {
                listener.onIrClick(summary);
            }
        });
        view.setOnLongClickListener(v -> {
            if (listener != null) {
                listener.onIrMenu(summary);
            }
            return true;
        });
        ImageButton menu = view.findViewById(R.id.device_menu);
        menu.setOnClickListener(v -> {
            if (listener != null) {
                listener.onIrMenu(summary);
            }
        });
    }

    private void bindEmpty(View view, EmptyRow row) {
        TextView text = view.findViewById(R.id.empty_hint_text);
        if (row.kind == EmptyRow.TV) {
            text.setText(R.string.tv_not_found_short);
            text.setOnClickListener(v -> {
                if (listener != null) {
                    listener.onTvEmptyClick();
                }
            });
        } else if (row.kind == EmptyRow.IR) {
            text.setText(R.string.ir_none_hint);
            text.setOnClickListener(v -> {
                if (listener != null) {
                    listener.onIrEmptyClick();
                }
            });
        } else {
            text.setText(R.string.ir_catalog_empty);
            text.setOnClickListener(null);
        }
    }
}
