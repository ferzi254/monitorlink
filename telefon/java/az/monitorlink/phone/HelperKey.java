package az.monitorlink.phone;

import az.monitorlink.common.Link;
import java.security.SecureRandom;

/** Identity for the connection between the application and its helper: both know one shared key. */
final class HelperKey implements Link.Identity {
    private final byte[] key;
    private final byte[] id = new byte[16];

    HelperKey(byte[] key) {
        this.key = key;
        new SecureRandom().nextBytes(id);
    }

    @Override public byte[] selfId() { return id; }
    @Override public String selfName() { return "MonitorLink"; }
    @Override public byte[] pairKey(String peerId) { return key; }
    @Override public void savePairKey(String peerId, String peerName, byte[] key) { }
}
