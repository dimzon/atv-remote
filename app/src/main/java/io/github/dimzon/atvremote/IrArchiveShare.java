/*
 * ATV Remote — SPDX-License-Identifier: GPL-3.0-or-later
 */
package io.github.dimzon.atvremote;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;
import io.github.dimzon.atvremote.ir.IrEmitterRecord;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.UUID;

/** Builds a .pstr archive (remote or emitter) in cache and opens the share chooser. */
final class IrArchiveShare {
    private static final long KEEP_MS = 24L * 60L * 60L * 1000L;

    private IrArchiveShare() {
    }

    static void shareRemote(Activity activity, IrRemote remote, IrLayout layoutOverride,
                            List<IrPoolSignal> pool) {
        if (activity == null || remote == null) {
            return;
        }
        String name = remote.name == null ? "" : remote.name;
        try {
            byte[] bytes = IrRemoteArchiveCodec.writeArchive(remote, layoutOverride, pool);
            send(activity, name, bytes);
        } catch (IOException | RuntimeException e) {
            Toast.makeText(activity, R.string.ir_share_failed, Toast.LENGTH_LONG).show();
        }
    }

    static void shareEmitter(Activity activity, IrEmitterRecord record) {
        if (activity == null || record == null || record.uid == IrEmitterRecord.PHONE_ID) {
            return;
        }
        String name = record.name == null ? "" : record.name;
        try {
            byte[] bytes = IrEmitterArchiveCodec.writeArchive(record);
            send(activity, name, bytes);
        } catch (IOException | RuntimeException e) {
            Toast.makeText(activity, R.string.ir_share_failed, Toast.LENGTH_LONG).show();
        }
    }

    private static void send(Activity activity, String name, byte[] bytes) throws IOException {
        File dir = IrShareProvider.shareDir(activity);
        cleanupOld(dir);
        String token = UUID.randomUUID().toString().replace("-", "");
        File file = new File(dir, token + ".pstr");
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(bytes);
        }
        String displayName = IrShareProvider.sanitizeDisplayName(name);
        Uri uri = IrShareProvider.buildUri(activity, token, displayName);

        Intent send = new Intent(Intent.ACTION_SEND);
        send.setType(IrShareProvider.MIME);
        send.putExtra(Intent.EXTRA_STREAM, uri);
        send.putExtra(Intent.EXTRA_SUBJECT, name);
        send.setClipData(ClipData.newRawUri(displayName, uri));
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        Intent chooser = Intent.createChooser(send, activity.getString(R.string.ir_share_via));
        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        activity.startActivity(chooser);
    }

    private static void cleanupOld(File dir) {
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        long cutoff = System.currentTimeMillis() - KEEP_MS;
        for (File file : files) {
            if (file.isFile() && file.lastModified() < cutoff) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        }
    }
}
