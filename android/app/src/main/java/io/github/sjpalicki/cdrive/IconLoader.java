// SPDX-FileCopyrightText:  2026-2026 CDrive Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.sjpalicki.cdrive;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

// Decodes application icons (including multi-resolution Windows .ico files) off
// the main thread and caches the scaled bitmaps in memory.
final class IconLoader {
    private static final String TAG = LogTags.CDRIVE;

    private static final int CACHE_SIZE_KB = 4 * 1024;
    private static final int BYTES_PER_KB = 1024;
    private static final int MAX_ICON_BYTES = 4 * 1024 * 1024;
    private static final int READ_BUFFER_SIZE = 8 * 1024;
    private static final int TARGET_ICON_DP = 48;

    // Windows ICO binary layout constants
    private static final int ICO_HEADER_BYTES = 6;
    private static final int ICO_ENTRY_BYTES = 16;
    private static final int ICO_TYPE_ICON = 1;
    private static final int ICO_ZERO_DIMENSION = 256;
    private static final byte[] PNG_SIGNATURE = {
        (byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
    };

    private final ContentResolver resolver;
    private final int targetSizePx;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> cache = new LruCache<String, Bitmap>(CACHE_SIZE_KB) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return Math.max(1, value.getByteCount() / BYTES_PER_KB);
        }
    };
    private volatile boolean destroyed = false;

    IconLoader(Context context) {
        this.resolver = context.getApplicationContext().getContentResolver();
        final float density = context.getResources().getDisplayMetrics().density;
        this.targetSizePx = Math.max(1, Math.round(TARGET_ICON_DP * density));
    }

    void load(ImageView view, String iconUri, int fallbackResId) {
        view.setTag(iconUri);
        if (iconUri == null || iconUri.isEmpty()) {
            view.setImageResource(fallbackResId);
            return;
        }
        final Bitmap cached = cache.get(iconUri);
        if (cached != null) {
            view.setImageBitmap(cached);
            return;
        }
        view.setImageResource(fallbackResId);
        if (destroyed || worker.isShutdown()) {
            return;
        }
        try {
            worker.execute(() -> {
                if (destroyed) {
                    return;
                }
                final Bitmap decoded = decodeUri(iconUri);
                if (decoded != null) {
                    cache.put(iconUri, decoded);
                }
                mainHandler.post(() -> {
                    if (destroyed || !iconUri.equals(view.getTag())) {
                        return;
                    }
                    if (decoded != null) {
                        view.setImageBitmap(decoded);
                    } else {
                        view.setImageResource(fallbackResId);
                    }
                });
            });
        } catch (RejectedExecutionException ignored) {
            // Shutting down
        }
    }

    void shutdown() {
        destroyed = true;
        mainHandler.removeCallbacksAndMessages(null);
        worker.shutdown();
    }

    private Bitmap decodeUri(String iconUri) {
        final byte[] data;
        try (InputStream in = resolver.openInputStream(Uri.parse(iconUri))) {
            if (in == null) {
                return null;
            }
            data = readLimited(in, MAX_ICON_BYTES);
        } catch (Exception e) {
            Log.w(TAG, "Cannot load icon " + iconUri + ": " + e);
            return null;
        }
        if (data == null || data.length == 0) {
            return null;
        }
        final byte[] selected = extractBestIcoImage(data, targetSizePx);
        return decodeDownsampled(selected != null ? selected : data, targetSizePx);
    }

    private static byte[] readLimited(InputStream in, int maxBytes) throws IOException {
        final ByteArrayOutputStream out = new ByteArrayOutputStream();
        final byte[] buffer = new byte[READ_BUFFER_SIZE];
        int total = 0;
        int count;
        while ((count = in.read(buffer)) > 0) {
            total += count;
            if (total > maxBytes) {
                return null;
            }
            out.write(buffer, 0, count);
        }
        return out.toByteArray();
    }

    private static Bitmap decodeDownsampled(byte[] data, int targetPx) {
        final BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return BitmapFactory.decodeByteArray(data, 0, data.length);
        }
        final BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, targetPx);
        return BitmapFactory.decodeByteArray(data, 0, data.length, options);
    }

    static int computeInSampleSize(int width, int height, int targetPx) {
        int sampleSize = 1;
        if (targetPx <= 0) {
            return sampleSize;
        }
        while ((width / (sampleSize * 2)) >= targetPx
                && (height / (sampleSize * 2)) >= targetPx) {
            sampleSize *= 2;
        }
        return sampleSize;
    }

    static final class IcoEntry {
        final int width;
        final int height;
        final int bitCount;
        final int bytesInRes;
        final int imageOffset;
        final int directoryOffset;

        IcoEntry(int width, int height, int bitCount, int bytesInRes,
                 int imageOffset, int directoryOffset) {
            this.width = width;
            this.height = height;
            this.bitCount = bitCount;
            this.bytesInRes = bytesInRes;
            this.imageOffset = imageOffset;
            this.directoryOffset = directoryOffset;
        }
    }

    // Selects the best resolution/color-depth entry from a Windows .ico container,
    // returning null if data is not a valid .ico file.
    static IcoEntry selectBestIcoEntry(byte[] data, int targetPx) {
        if (data == null || data.length < ICO_HEADER_BYTES) {
            return null;
        }
        final int reserved = readUint16LE(data, 0);
        final int type = readUint16LE(data, 2);
        final int count = readUint16LE(data, 4);
        if (reserved != 0 || type != ICO_TYPE_ICON || count <= 0) {
            return null;
        }
        final long directoryEnd = (long) ICO_HEADER_BYTES + (long) count * ICO_ENTRY_BYTES;
        if (directoryEnd > data.length) {
            return null;
        }

        IcoEntry best = null;
        for (int i = 0; i < count; ++i) {
            final int dirOffset = ICO_HEADER_BYTES + i * ICO_ENTRY_BYTES;
            final int rawWidth = data[dirOffset] & 0xFF;
            final int rawHeight = data[dirOffset + 1] & 0xFF;
            final int width = (rawWidth == 0) ? ICO_ZERO_DIMENSION : rawWidth;
            final int height = (rawHeight == 0) ? ICO_ZERO_DIMENSION : rawHeight;
            final int bitCount = readUint16LE(data, dirOffset + 6);
            final long bytesInRes = readUint32LE(data, dirOffset + 8);
            final long imageOffset = readUint32LE(data, dirOffset + 12);
            if (bytesInRes <= 0 || imageOffset < directoryEnd
                    || imageOffset + bytesInRes > data.length) {
                continue;
            }
            final IcoEntry candidate = new IcoEntry(
                    width, height, bitCount, (int) bytesInRes, (int) imageOffset, dirOffset);
            if (isBetterEntry(candidate, best, targetPx)) {
                best = candidate;
            }
        }
        return best;
    }

    // Returns either a raw embedded PNG or a single-entry .ico wrapping only the
    // best entry so BitmapFactory decodes that exact resolution and bit depth.
    static byte[] extractBestIcoImage(byte[] data, int targetPx) {
        final IcoEntry best = selectBestIcoEntry(data, targetPx);
        if (best == null) {
            return null;
        }
        if (hasPngSignature(data, best.imageOffset, best.bytesInRes)) {
            final byte[] png = new byte[best.bytesInRes];
            System.arraycopy(data, best.imageOffset, png, 0, best.bytesInRes);
            return png;
        }
        final int headerAndEntry = ICO_HEADER_BYTES + ICO_ENTRY_BYTES;
        final byte[] singleIco = new byte[headerAndEntry + best.bytesInRes];
        // ICO header: reserved=0, type=1, count=1
        singleIco[2] = ICO_TYPE_ICON;
        singleIco[4] = 1;
        // Copy the selected 16-byte directory entry and rewrite its image offset to 22
        System.arraycopy(data, best.directoryOffset, singleIco, ICO_HEADER_BYTES, ICO_ENTRY_BYTES);
        writeUint32LE(singleIco, ICO_HEADER_BYTES + 12, headerAndEntry);
        System.arraycopy(data, best.imageOffset, singleIco, headerAndEntry, best.bytesInRes);
        return singleIco;
    }

    private static boolean isBetterEntry(IcoEntry candidate, IcoEntry current, int targetPx) {
        if (current == null) {
            return true;
        }
        final int candMax = Math.max(candidate.width, candidate.height);
        final int currMax = Math.max(current.width, current.height);
        final boolean candMeetsTarget = candMax >= targetPx;
        final boolean currMeetsTarget = currMax >= targetPx;
        if (candMeetsTarget != currMeetsTarget) {
            return candMeetsTarget;
        }
        if (candMeetsTarget) {
            // Both meet target: prefer higher bit depth first, then closest size >= target
            if (candidate.bitCount != current.bitCount) {
                return candidate.bitCount > current.bitCount;
            }
            return candMax < currMax;
        }
        // Neither meets target: prefer largest dimensions, then highest bit depth
        final int candArea = candidate.width * candidate.height;
        final int currArea = current.width * current.height;
        if (candArea != currArea) {
            return candArea > currArea;
        }
        return candidate.bitCount > current.bitCount;
    }

    private static boolean hasPngSignature(byte[] data, int offset, int length) {
        if (length < PNG_SIGNATURE.length) {
            return false;
        }
        for (int i = 0; i < PNG_SIGNATURE.length; ++i) {
            if (data[offset + i] != PNG_SIGNATURE[i]) {
                return false;
            }
        }
        return true;
    }

    private static int readUint16LE(byte[] data, int offset) {
        return (data[offset] & 0xFF) | ((data[offset + 1] & 0xFF) << 8);
    }

    private static long readUint32LE(byte[] data, int offset) {
        return (data[offset] & 0xFFL)
                | ((data[offset + 1] & 0xFFL) << 8)
                | ((data[offset + 2] & 0xFFL) << 16)
                | ((data[offset + 3] & 0xFFL) << 24);
    }

    private static void writeUint32LE(byte[] data, int offset, int value) {
        data[offset] = (byte) (value & 0xFF);
        data[offset + 1] = (byte) ((value >>> 8) & 0xFF);
        data[offset + 2] = (byte) ((value >>> 16) & 0xFF);
        data[offset + 3] = (byte) ((value >>> 24) & 0xFF);
    }
}
