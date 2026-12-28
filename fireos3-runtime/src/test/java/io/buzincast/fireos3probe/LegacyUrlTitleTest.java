package io.buzincast.fireos3probe;

import org.junit.Test;
import static org.junit.Assert.assertEquals;

public class LegacyUrlTitleTest {
    @Test public void preservesUnicodeOnOneLine() {
        assertEquals("Vídeo teste",LegacyUrlTitle.display(" \t Vídeo\r\n\u00a0teste \t"));
        assertEquals("東京 — A/B",LegacyUrlTitle.display(new StringBuilder("東京 — A/B")));
    }
    @Test public void fallsBackForMissingOrOversizedMetadata() {
        assertEquals("",LegacyUrlTitle.display(null));
        assertEquals("",LegacyUrlTitle.display("\t\u0000\r\n"));
        String max=new String(new char[512]).replace('\0','x');
        assertEquals(max,LegacyUrlTitle.display(max));
        assertEquals("",LegacyUrlTitle.display(max+"x"));
    }
    @Test public void dropsPlaybackAddressesAndSignedQueries() {
        for(String raw:new String[]{"https://example.org/movie?token=secret","File: http://example.org/movie",
                " /movie.mp4","//example.org/movie","movie.mp4?token=secret"})
            assertEquals("",LegacyUrlTitle.display(raw));
    }
}
