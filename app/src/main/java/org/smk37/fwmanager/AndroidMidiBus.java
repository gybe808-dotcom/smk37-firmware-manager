// SPDX-License-Identifier: GPL-3.0-only
package org.smk37.fwmanager;

import android.content.Context;
import android.media.midi.MidiDevice;
import android.media.midi.MidiDeviceInfo;
import android.media.midi.MidiInputPort;
import android.media.midi.MidiManager;
import android.media.midi.MidiOutputPort;
import android.media.midi.MidiReceiver;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;

import org.smk37.fwmanager.core.Link;
import org.smk37.fwmanager.core.MidiBus;
import org.smk37.fwmanager.core.SysexAssembler;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** The USB MIDI devices Android knows, as MidiBus candidates (one per in/out port pair). */
public final class AndroidMidiBus implements MidiBus {
    private static final int QMAX = 256;
    private final MidiManager mm;
    private final Handler handler;
    private final Set<Integer> present = ConcurrentHashMap.newKeySet();

    public AndroidMidiBus(Context ctx) {
        mm = (MidiManager) ctx.getSystemService(Context.MIDI_SERVICE);
        HandlerThread ht = new HandlerThread("midi");
        ht.start();
        handler = new Handler(ht.getLooper());
        if (mm != null) {
            for (MidiDeviceInfo i : mm.getDevices()) present.add(i.getId());
            mm.registerDeviceCallback(new MidiManager.DeviceCallback() {
                @Override public void onDeviceAdded(MidiDeviceInfo info) { present.add(info.getId()); }
                @Override public void onDeviceRemoved(MidiDeviceInfo info) { present.remove(info.getId()); }
            }, handler);
        }
    }

    public boolean available() { return mm != null; }

    static String nameOf(MidiDeviceInfo info) {
        Bundle p = info.getProperties();
        String n = p.getString(MidiDeviceInfo.PROPERTY_NAME);
        if (n == null || n.isEmpty()) n = p.getString(MidiDeviceInfo.PROPERTY_PRODUCT);
        return n == null ? "USB MIDI device " + info.getId() : n;
    }

    @Override public List<Candidate> candidates() {
        List<Candidate> out = new ArrayList<>();
        if (mm == null) return out;
        for (final MidiDeviceInfo info : mm.getDevices()) {
            if (info.getType() != MidiDeviceInfo.TYPE_USB) continue;    // never probe virtual or Bluetooth gear
            present.add(info.getId());
            int pairs = Math.min(info.getInputPortCount(), info.getOutputPortCount());
            for (int i = 0; i < pairs; i++) {
                final int port = i;
                final String name = nameOf(info) + (pairs > 1 ? " (port " + (i + 1) + ")" : "");
                out.add(new Candidate() {
                    @Override public String name() { return name; }
                    @Override public Link open(long ms) throws InterruptedException { return openPair(info, port, ms); }
                });
            }
        }
        return out;
    }

    private Link openPair(MidiDeviceInfo info, int port, long ms) throws InterruptedException {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<MidiDevice> ref = new AtomicReference<>();
        mm.openDevice(info, dev -> { ref.set(dev); latch.countDown(); }, handler);
        if (!latch.await(ms, TimeUnit.MILLISECONDS)) {
            // it may still open later: close it then
            new Thread(() -> { try { if (latch.await(10, TimeUnit.SECONDS) && ref.get() != null) ref.get().close(); } catch (Exception ignored) { } }).start();
            return null;
        }
        MidiDevice dev = ref.get();
        if (dev == null) return null;
        MidiInputPort in = dev.openInputPort(port);      // the port we send to
        MidiOutputPort outp = dev.openOutputPort(port);   // the port we receive from
        if (in == null || outp == null) {
            closeQuietly(in); closeQuietly(outp); closeQuietly(dev);
            return null;
        }
        return new AndroidLink(info.getId(), dev, in, outp);
    }

    private static void closeQuietly(java.io.Closeable c) { try { if (c != null) c.close(); } catch (Exception ignored) { } }

    private final class AndroidLink implements Link {
        final int id; final MidiDevice dev; final MidiInputPort in; final MidiOutputPort out;
        final LinkedBlockingQueue<byte[]> q = new LinkedBlockingQueue<>();
        volatile int dropped = 0; volatile boolean closed = false;
        final SysexAssembler asm = new SysexAssembler(msg -> {
            if (q.size() >= QMAX) { q.poll(); dropped++; }
            q.offer(msg);
        });
        final MidiReceiver receiver = new MidiReceiver() {
            @Override public void onSend(byte[] data, int offset, int count, long timestamp) { asm.feed(data, offset, count); }
        };

        AndroidLink(int id, MidiDevice dev, MidiInputPort in, MidiOutputPort out) {
            this.id = id; this.dev = dev; this.in = in; this.out = out;
            out.connect(receiver);
        }

        @Override public boolean lost() { return !present.contains(id); }
        @Override public int dropped() { return dropped; }
        @Override public void drain() { q.clear(); }

        @Override public boolean send(byte[] sysex) {
            if (closed || lost()) return false;
            try { in.send(sysex, 0, sysex.length); return true; }   // MidiReceiver.send splits by getMaxMessageSize()
            catch (IOException e) { return false; }
        }

        @Override public byte[] read(long ms) throws InterruptedException { return q.poll(ms, TimeUnit.MILLISECONDS); }

        @Override public void close() {
            if (closed) return;
            closed = true;
            try { out.disconnect(receiver); } catch (Exception ignored) { }
            closeQuietly(in); closeQuietly(out); closeQuietly(dev);
        }
    }
}
