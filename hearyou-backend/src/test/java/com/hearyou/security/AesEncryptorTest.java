package com.hearyou.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AesEncryptorTest {

    private static final String TEST_KEY_BASE64 = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";

    @Test
    void shouldEncryptAndDecryptWithRandomIv() {
        AesEncryptor encryptor = new AesEncryptor(TEST_KEY_BASE64);
        String original = "学生心理倾诉隐私文本：近期失眠焦虑";

        String enc1 = encryptor.encrypt(original);
        String enc2 = encryptor.encrypt(original);

        assertNotEquals(original, enc1);
        assertNotEquals(enc1, enc2, "GCM random IV must produce distinct ciphertexts");
        assertEquals(original, encryptor.decrypt(enc1));
        assertEquals(original, encryptor.decrypt(enc2));
    }
}
