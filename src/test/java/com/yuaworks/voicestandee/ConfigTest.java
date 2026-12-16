package com.yuaworks.voicestandee;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ConfigTest {

    @Test
    void theExtraTokensAreSplitByCommasSemicolonsAndSpacesWithoutRepeatsOrTheMainToken() {
        assertEquals(List.of("b", "c", "d"), Config.parseTokens(" b, c;d  b ,main", "main"));
        assertEquals(List.of(), Config.parseTokens("", "main"));
        assertEquals(List.of(), Config.parseTokens(null, "main"));
        assertEquals(List.of(), Config.parseTokens(" , ;", "main"));
    }

    @Test
    void theExcludedChannelsAreIdsSplitLikeTheTokens() {
        assertEquals(Set.of(1L, 2L, 3L), Config.parseChannelIds(" 1, 2;3\t 2 "));
        assertEquals(Set.of(), Config.parseChannelIds(""));
        assertEquals(Set.of(), Config.parseChannelIds(null));
        assertEquals(Set.of(), Config.parseChannelIds(" , ;"));
    }

    @Test
    void aMistypedChannelIdIsNotSilentlyIgnored() {
        assertThrows(IllegalStateException.class, () -> Config.parseChannelIds("1,#lobby"));
    }
}
