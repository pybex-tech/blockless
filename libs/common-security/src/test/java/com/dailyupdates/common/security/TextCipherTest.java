package com.dailyupdates.common.security;

import java.util.Base64;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TextCipherTest {

    private static final String KEY_A = Base64.getEncoder().encodeToString("a".repeat(32).getBytes());
    private static final String KEY_B = Base64.getEncoder().encodeToString("b".repeat(32).getBytes());

    private final TextCipher cipher = new TextCipher(KEY_A, KEY_B);

    @Test
    void decryptsWhatItEncrypted() {
        String encrypted = cipher.encrypt("+915550104821");
        assertThat(encrypted).doesNotContain("5550104821");
        assertThat(cipher.decrypt(encrypted)).isEqualTo("+915550104821");
        assertThat(cipher.encrypt("+915550104821")).isNotEqualTo(encrypted);
    }

    @Test
    void hashesTheSameTextTheSameWay() {
        assertThat(cipher.hash("x")).isEqualTo(cipher.hash("x")).isNotEqualTo(cipher.hash("y"));
    }

    @Test
    void refusesTamperedTextAndBadKeys() {
        String encrypted = cipher.encrypt("text");
        byte[] bytes = Base64.getDecoder().decode(encrypted);
        bytes[bytes.length - 1] ^= 1;
        assertThatThrownBy(() -> cipher.decrypt(Base64.getEncoder().encodeToString(bytes))).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new TextCipher(KEY_A, KEY_A)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TextCipher("c2hvcnQ=", KEY_B)).isInstanceOf(IllegalArgumentException.class);
    }
}
