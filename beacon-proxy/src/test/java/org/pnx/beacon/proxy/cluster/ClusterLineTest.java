package org.pnx.beacon.proxy.cluster;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ClusterLineTest {

    @Test
    void readsLinesUpToTheLimit() throws IOException {
        BufferedReader reader = new BufferedReader(new StringReader("{\"a\":1}\r\nsecond\nlast"));
        assertEquals("{\"a\":1}", ClusterManager.readLine(reader, 64));
        assertEquals("second", ClusterManager.readLine(reader, 64));
        assertEquals("last", ClusterManager.readLine(reader, 64));
        assertNull(ClusterManager.readLine(reader, 64));
    }

    @Test
    void refusesAnEndlessLineWithoutBufferingIt() {
        // A reader that never ends a line: the limit must stop it, not the memory.
        Reader endless = new Reader() {
            @Override
            public int read(char[] buffer, int offset, int length) {
                java.util.Arrays.fill(buffer, offset, offset + length, 'x');
                return length;
            }

            @Override
            public void close() {
            }
        };
        assertThrows(IOException.class, () -> ClusterManager.readLine(new BufferedReader(endless), 1024));
    }

    @Test
    void aBurstIsWrittenAsLinesTheReaderSplits() throws Exception {
        java.io.StringWriter out = new java.io.StringWriter();
        ClusterManager.writeLines(out, java.util.List.of("{\"a\":1}", "{\"b\":2}"));
        java.io.Reader reader = new java.io.StringReader(out.toString());
        assertEquals("{\"a\":1}", ClusterManager.readLine(reader, 64));
        assertEquals("{\"b\":2}", ClusterManager.readLine(reader, 64));
        assertEquals(null, ClusterManager.readLine(reader, 64));
    }
}
