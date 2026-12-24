package com.pellerex.api.telemetry;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.common.Attributes;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A value too long for the node collector is cut at its limit, in bytes as sent, and says that it was cut. */
class ValueCutterTest {

    private static final AttributeKey<String> CORRELATION_ID = AttributeKey.stringKey("CorrelationId");

    /** Characters of one, two, three and four bytes. */
    @ParameterizedTest
    @ValueSource(strings = {"a", "é", "€", "😀"})
    void aTextOverTheLimit_IsCutBetweenTwoCharactersAndFillsTheLimitWithItsEnding(String character) {
        String cut = ValueCutter.cut(character.repeat(5_000), 4_096);

        int bytesOfACharacter = character.getBytes(StandardCharsets.UTF_8).length;
        assertThat(cut).endsWith("[cut]");
        assertThat(cut.substring(0, cut.length() - "[cut]".length())).isEqualTo(character.repeat((4_096 - "[cut]".length()) / bytesOfACharacter));
        assertThat(cut.getBytes(StandardCharsets.UTF_8).length).isBetween(4_096 - bytesOfACharacter + 1, 4_096);
    }

    @ParameterizedTest
    @ValueSource(strings = {"a", "é", "😀"})
    void aTextThatJustFits_IsSentAsItWas(String character) {
        String text = character.repeat(4_096 / character.getBytes(StandardCharsets.UTF_8).length);

        assertThat(ValueCutter.cut(text, 4_096)).isSameAs(text);
        assertThat(ValueCutter.cut(text + "a", 4_096)).endsWith("[cut]");
    }

    @Test
    void aStack_MayBeEightTimesAsLongAsAnyOtherValue() {
        Attributes cut = ValueCutter.cut(Attributes.of(ValueCutter.EXCEPTION_STACKTRACE, "s".repeat(40_000), CORRELATION_ID, "c".repeat(40_000)));

        assertThat(cut.get(ValueCutter.EXCEPTION_STACKTRACE)).hasSize(32_768).endsWith("s[cut]");
        assertThat(cut.get(CORRELATION_ID)).hasSize(4_096).endsWith("c[cut]");
        assertThat(cut.size()).isEqualTo(2);
    }

    /** Nearly every record is like this one, so nothing is copied for it. */
    @Test
    void attributesWithNoLongValue_AreSentAsTheyWere() {
        Attributes attributes = Attributes.of(CORRELATION_ID, "42", AttributeKey.longKey("server.port"), 8080L);

        assertThat(ValueCutter.cut(attributes)).isSameAs(attributes);
    }

    @Test
    void aLongList_IsSentAsItsTextCut_SinceAListIsOneValue() {
        AttributeKey<List<String>> list = AttributeKey.stringArrayKey("orders");

        Attributes cut = ValueCutter.cut(Attributes.of(list, Collections.nCopies(1_000, "order-42")));

        assertThat(cut.get(list)).isNull();
        assertThat(cut.get(AttributeKey.stringKey("orders"))).hasSize(4_096).startsWith("[order-42, ").endsWith("[cut]");
    }
}
