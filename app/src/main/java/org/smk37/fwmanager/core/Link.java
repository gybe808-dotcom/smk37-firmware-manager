// SPDX-License-Identifier: GPL-3.0-only
package org.smk37.fwmanager.core;

/** One MIDI in/out pair of a device, carrying whole SysEx messages. */
public interface Link {
    /** false when the device is gone. */
    boolean send(byte[] sysex);
    /** The next whole SysEx message, or null after ms. */
    byte[] read(long ms) throws InterruptedException;
    void drain();
    /** The device has left the USB. */
    boolean lost();
    /** Messages dropped because the queue was full. */
    int dropped();
    void close();
}
