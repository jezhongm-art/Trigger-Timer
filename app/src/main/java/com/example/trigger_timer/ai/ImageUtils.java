package com.example.trigger_timer.ai;

import android.content.ContentResolver;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * Utility class for memory-efficient and background-safe image processing for AI Chat.
 *
 * Guarantees:
 * - Subsampled decoding via inSampleSize to prevent OOM on large (e.g. 48MP) camera photos.
 * - In-bounds pre-pass with zero pixel memory allocation.
 * - Downscaling to a maximum dimension (default 1024px) for Gemini multimodal input.
 * - JPEG compression executed off the Main Thread.
 * - Fast, non-blocking Base64 encoding.
 */
public class ImageUtils {

    private static final String TAG = "ImageUtils";

    public static final int DEFAULT_MAX_DIMENSION = 1024;
    public static final int DEFAULT_JPEG_QUALITY = 80;

    public static class ProcessedImageResult {
        public final byte[] jpegBytes;
        public final Bitmap previewBitmap;
        public final int originalWidth;
        public final int originalHeight;
        public final int finalWidth;
        public final int finalHeight;

        public ProcessedImageResult(byte[] jpegBytes, Bitmap previewBitmap,
                                    int originalWidth, int originalHeight,
                                    int finalWidth, int finalHeight) {
            this.jpegBytes = jpegBytes;
            this.previewBitmap = previewBitmap;
            this.originalWidth = originalWidth;
            this.originalHeight = originalHeight;
            this.finalWidth = finalWidth;
            this.finalHeight = finalHeight;
        }
    }

    /**
     * Calculates the largest power-of-two inSampleSize that results in dimensions >= requested dimensions.
     */
    public static int calculateInSampleSize(int width, int height, int reqWidth, int reqHeight) {
        if (width <= 0 || height <= 0 || reqWidth <= 0 || reqHeight <= 0) {
            return 1;
        }
        int inSampleSize = 1;
        while ((width / inSampleSize) > reqWidth || (height / inSampleSize) > reqHeight) {
            inSampleSize *= 2;
        }
        return Math.max(1, inSampleSize);
    }

    /**
     * Decodes and downscales an image from a content Uri with bounded memory usage.
     * Must be called from a background worker thread.
     */
    public static ProcessedImageResult processImageFromUri(Context context, Uri uri, int maxDimension, int jpegQuality) throws Exception {
        if (context == null || uri == null) {
            throw new IllegalArgumentException("Context and Uri must not be null");
        }

        ContentResolver cr = context.getContentResolver();

        // Pass 1: Read bounds only (allocates 0 pixel memory)
        BitmapFactory.Options boundsOptions = new BitmapFactory.Options();
        boundsOptions.inJustDecodeBounds = true;
        try (InputStream is = cr.openInputStream(uri)) {
            if (is == null) {
                throw new IllegalArgumentException("Cannot open input stream for URI: " + uri);
            }
            BitmapFactory.decodeStream(is, null, boundsOptions);
        }

        int origW = boundsOptions.outWidth;
        int origH = boundsOptions.outHeight;
        if (origW <= 0 || origH <= 0) {
            throw new IllegalArgumentException("Invalid image dimensions: " + origW + "x" + origH);
        }

        // Calculate subsample size (power of 2)
        int sampleSize = calculateInSampleSize(origW, origH, maxDimension, maxDimension);

        // Pass 2: Subsampled decode
        BitmapFactory.Options decodeOptions = new BitmapFactory.Options();
        decodeOptions.inSampleSize = sampleSize;
        decodeOptions.inJustDecodeBounds = false;

        Bitmap decoded;
        try (InputStream is = cr.openInputStream(uri)) {
            if (is == null) {
                throw new IllegalArgumentException("Cannot open input stream for URI: " + uri);
            }
            decoded = BitmapFactory.decodeStream(is, null, decodeOptions);
        }

        if (decoded == null) {
            throw new IllegalStateException("Failed to decode image from URI");
        }

        // Pass 3: Precision scale if still larger than maxDimension
        int width = decoded.getWidth();
        int height = decoded.getHeight();
        Bitmap finalBitmap = decoded;

        if (width > maxDimension || height > maxDimension) {
            float ratio = Math.min((float) maxDimension / width, (float) maxDimension / height);
            int targetW = Math.max(1, Math.round(width * ratio));
            int targetH = Math.max(1, Math.round(height * ratio));
            finalBitmap = Bitmap.createScaledBitmap(decoded, targetW, targetH, true);
            if (finalBitmap != decoded) {
                decoded.recycle();
            }
        }

        // Pass 4: Compress to JPEG byte array
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        finalBitmap.compress(Bitmap.CompressFormat.JPEG, jpegQuality, baos);
        byte[] jpegBytes = baos.toByteArray();

        return new ProcessedImageResult(jpegBytes, finalBitmap, origW, origH, finalBitmap.getWidth(), finalBitmap.getHeight());
    }

    /**
     * Encodes byte array to Base64 string without line breaks.
     * Uses java.util.Base64 with fallback to android.util.Base64.
     */
    public static String encodeToBase64(byte[] bytes) {
        if (bytes == null || bytes.length == 0) {
            return "";
        }
        try {
            return java.util.Base64.getEncoder().encodeToString(bytes);
        } catch (Throwable t) {
            return android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP);
        }
    }
}
