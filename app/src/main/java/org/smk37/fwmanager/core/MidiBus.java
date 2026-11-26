// SPDX-License-Identifier: GPL-3.0-only
package org.smk37.fwmanager.core;

import java.util.List;

/** The MIDI devices the updater may probe (Android: USB MIDI devices; tests: a simulated keyboard). */
public interface MidiBus {
    interface Candidate {
        String name();
        /** Opens the pair, or returns null (in use, or it did not open within ms). */
        Link open(long ms) throws InterruptedException;
    }
    List<Candidate> candidates();
}
