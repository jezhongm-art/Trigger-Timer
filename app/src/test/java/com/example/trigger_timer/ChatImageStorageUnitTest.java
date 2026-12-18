package com.example.trigger_timer;

import com.example.trigger_timer.ai.ChatImageStorage;
import com.example.trigger_timer.ai.ChatMessage;

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * FIX-05: file-backed chat images and backward-compatible ChatMessage JSON.
 */
public class ChatImageStorageUnitTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void testToJsonWritesFilePathAndOmitsBase64() throws Exception {
        ChatMessage msg = new ChatMessage(ChatMessage.Sender.USER, "写真", "QUJD");
        msg.setImageFilePath("/data/files/chat_images/a.jpg");

        JSONObject obj = msg.toJsonObject();

        assertEquals("/data/files/chat_images/a.jpg", obj.getString("imageFilePath"));
        assertFalse("File-backed image must not inline Base64", obj.has("imageBase64"));

        ChatMessage restored = ChatMessage.fromJsonObject(obj);
        assertNotNull(restored);
        assertEquals("/data/files/chat_images/a.jpg", restored.getImageFilePath());
        assertNull(restored.getImageBase64());
        assertTrue(restored.hasImage());
    }

    @Test
    public void testLegacyBase64JsonStillRestores() throws Exception {
        JSONObject legacy = new JSONObject();
        legacy.put("id", "legacy_1");
        legacy.put("sender", "USER");
        legacy.put("text", "旧データ");
        legacy.put("imageBase64", "QUJD");

        ChatMessage restored = ChatMessage.fromJsonObject(legacy);

        assertNotNull(restored);
        assertNull(restored.getImageFilePath());
        assertEquals("QUJD", restored.getImageBase64());
        assertTrue(restored.hasImage());
        assertArrayEquals("ABC".getBytes(), ChatImageStorage.decodeBase64("QUJD"));
    }

    @Test
    public void testSaveDeleteAndClearImages() throws Exception {
        File dir = tmp.newFolder("files", "chat_images");
        byte[] jpeg = new byte[]{1, 2, 3};

        String path = ChatImageStorage.saveJpegToDir(dir, "123_0.45/../x", jpeg);
        assertNotNull(path);
        File saved = new File(path);
        assertTrue(saved.isFile());
        assertEquals(dir.getCanonicalPath(), saved.getParentFile().getCanonicalPath());
        assertEquals("123_0_45____x.jpg", saved.getName());
        assertNull(ChatImageStorage.saveJpegToDir(dir, "empty", new byte[0]));

        // Files outside chat_images must never be deleted
        File outside = tmp.newFile("outside.jpg");
        ChatImageStorage.deleteImage(outside.getAbsolutePath());
        assertTrue(outside.exists());

        ChatImageStorage.deleteImage(path);
        assertFalse(saved.exists());

        ChatImageStorage.saveJpegToDir(dir, "a", jpeg);
        ChatImageStorage.saveJpegToDir(dir, "b", jpeg);
        ChatImageStorage.clearAllImagesInDir(dir);
        assertEquals(0, dir.listFiles().length);
        assertTrue(outside.exists());
    }
}
