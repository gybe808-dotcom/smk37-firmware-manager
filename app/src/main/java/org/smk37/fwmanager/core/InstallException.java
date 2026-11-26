// SPDX-License-Identifier: GPL-3.0-only
package org.smk37.fwmanager.core;

/** An install that stopped. code: notfound, model, other, oldstock, timeout, lost, stopped, noloader, foreign,
 *  norequest, toomany, badreq, noreturn, mismatch, format, damaged, busy. written: data may have been written. */
public class InstallException extends Exception {
    public final String code, detail;
    public final boolean written;
    public InstallException(String code, String msg) { this(code, msg, "", false); }
    public InstallException(String code, String msg, String detail, boolean written) {
        super(msg); this.code = code; this.detail = detail; this.written = written;
    }
}
