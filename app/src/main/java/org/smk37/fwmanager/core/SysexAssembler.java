// SPDX-License-Identifier: GPL-3.0-only
package org.smk37.fwmanager.core;

import java.io.ByteArrayOutputStream;

/** Reassembles SysEx messages from a MIDI byte stream that may arrive in pieces. Real-time bytes (0xF8..0xFF)
 *  inside a message are skipped; any other status byte aborts it. */
public final class SysexAssembler {
    public interface Sink { void onSysex(byte[] msg); }
    private final Sink sink;
    private final ByteArrayOutputStream buf = new ByteArrayOutputStream();
    private boolean in = false;
    private static final int MAX = 64 * 1024;

    public SysexAssembler(Sink sink) { this.sink = sink; }

    public synchronized void feed(byte[] data, int off, int count) {
        for (int i = off; i < off + count; i++) {
            int b = data[i] & 0xFF;
            if (b == 0xF0) { buf.reset(); buf.write(b); in = true; }
            else if (!in) { /* outside SysEx: notes etc. are ignored */ }
            else if (b == 0xF7) { buf.write(b); in = false; sink.onSysex(buf.toByteArray()); buf.reset(); }
            else if (b >= 0xF8) { /* real-time: skip */ }
            else if (b >= 0x80) { in = false; buf.reset(); }
            else { buf.write(b); if (buf.size() > MAX) { in = false; buf.reset(); } }
        }
    }
}
