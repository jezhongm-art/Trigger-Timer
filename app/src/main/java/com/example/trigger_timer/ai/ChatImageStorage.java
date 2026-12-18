package com.example.trigger_timer.ai;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.util.UUID;

/**
 * Stores chat image attachments as JPEG files under files/chat_images/ instead of
 * Base64 strings inside SharedPreferences, and provides subsampled thumbnail decoding.
 */
public final class ChatImageStorage {

    private static final String TAG = "ChatImageStorage";
    private static final String IMAGE_DIR_NAME = "chat_images";
    public static final int THUMBNAIL_MAX_DIMENSION = 512;

    private ChatImageStorage() {}

    public static File getImageDir(Context context) {
        File dir = new File(context.getApplicationContext().getFilesDir(), IMAGE_DIR_NAME);
        if (!dir.exists()) {
            dir.mkdirs();
        }
        return dir;
    }

    public static String saveJpeg(Context context, String messageId, byte[] jpegBytes) {
        if (context == null || jpegBytes == null || jpegBytes.length == 0) return null;
        try {
            return saveJpegToDir(getImageDir(context), messageId, jpegBytes);
        } catch (Exception e) {
            Log.e(TAG, "Failed to resolve chat image directory", e);
            return null;
        }
    }

    public static String saveJpegToDir(File dir, String messageId, byte[] jpegBytes) {
        if (dir == null || jpegBytes == null || jpegBytes.length == 0) return null;
        if (!dir.exists()) {
            dir.mkdirs();
        }
        File file = new File(dir, sanitizeFileName(messageId) + ".jpg");
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(jpegBytes);
            return file.getAbsolutePath();
        } catch (Exception e) {
            Log.e(TAG, "Failed to save chat image: " + file, e);
            return null;
        }
    }

    static String sanitizeFileName(String messageId) {
        String safe = messageId != null ? messageId.replaceAll("[^A-Za-z0-9_-]", "_") : "";
        return safe.isEmpty() ? UUID.randomUUID().toString() : safe;
    }

    /**
     * Deletes the file only when it lives directly inside a chat_images directory.
     */
    public static void deleteImage(String filePath) {
        if (filePath == null || filePath.isEmpty()) return;
        File file = new File(filePath);
        File parent = file.getParentFile();
        if (file.isFile() && parent != null && IMAGE_DIR_NAME.equals(parent.getName())) {
            if (!file.delete()) {
                Log.w(TAG, "Failed to delete chat image: " + filePath);
            }
        }
    }

    public static void clearAllImages(Context context) {
        if (context == null) return;
        try {
            clearAllImagesInDir(getImageDir(context));
        } catch (Exception e) {
            Log.e(TAG, "Failed to clear chat images", e);
        }
    }

    public static void clearAllImagesInDir(File dir) {
        if (dir == null || !IMAGE_DIR_NAME.equals(dir.getName())) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isFile() && !f.delete()) {
                Log.w(TAG, "Failed to delete chat image: " + f);
            }
        }
    }

    public static Bitmap decodeSampledFromFile(String filePath, int maxDimension) {
        if (filePath == null || filePath.isEmpty() || !new File(filePath).isFile()) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(filePath, bounds);
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = ImageUtils.calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDimension, maxDimension);
        return BitmapFactory.decodeFile(filePath, opts);
    }

    public static Bitmap decodeSampledFromBase64(String base64, int maxDimension) {
        if (base64 == null || base64.isEmpty()) return null;
        byte[] bytes = decodeBase64(base64);
        if (bytes == null || bytes.length == 0) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = ImageUtils.calculateInSampleSize(bounds.outWidth, bounds.outHeight, maxDimension, maxDimension);
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
    }

    /**
     * Decodes legacy Base64 image data (tolerates line breaks). Returns null on malformed input.
     */
    public static byte[] decodeBase64(String base64) {
        if (base64 == null || base64.isEmpty()) return null;
        try {
            return java.util.Base64.getMimeDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            Log.w(TAG, "Malformed Base64 image data", e);
            return null;
        }
    }
}
