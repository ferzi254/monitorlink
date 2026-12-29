package az.monitorlink.common;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import java.security.SecureRandom;

/** This installation's identity and the keys of paired devices, kept in private preferences. */
public final class Store implements Link.Identity {
    private final SharedPreferences p;

    public Store(Context c) { p = c.getApplicationContext().getSharedPreferences("link", Context.MODE_PRIVATE); }

    @Override public synchronized byte[] selfId() {
        String id = p.getString("id", null);
        if (id == null) {
            byte[] b = new byte[16];
            new SecureRandom().nextBytes(b);
            id = Link.hex(b);
            p.edit().putString("id", id).commit();
        }
        return Link.unhex(id);
    }

    @Override public String selfName() {
        String model = Build.MODEL == null ? "Android" : Build.MODEL;
        String maker = Build.MANUFACTURER == null ? "" : Build.MANUFACTURER;
        String name = model.toLowerCase().startsWith(maker.toLowerCase()) ? model : maker + " " + model;
        return name.length() > 60 ? name.substring(0, 60) : name;
    }

    @Override public byte[] pairKey(String peerId) {
        String k = p.getString("key_" + peerId, null);
        return k == null ? null : Link.unhex(k);
    }

    @Override public void savePairKey(String peerId, String peerName, byte[] key) {
        p.edit().putString("key_" + peerId, Link.hex(key)).remove("bad_" + peerId).commit();
    }

    public boolean isPaired(String peerId) { return p.contains("key_" + peerId); }

    /** One refusal can be a leftover of a broken session, so the key is only forgotten after two. */
    public void keyRejected(String peerId) {
        int n = p.getInt("bad_" + peerId, 0) + 1;
        if (n >= 2) p.edit().remove("key_" + peerId).remove("bad_" + peerId).commit();
        else p.edit().putInt("bad_" + peerId, n).commit();
    }

    public void keyAccepted(String peerId) {
        if (p.contains("bad_" + peerId)) p.edit().remove("bad_" + peerId).commit();
    }

    public void forgetAll() {
        String id = p.getString("id", null);
        SharedPreferences.Editor e = p.edit().clear();
        if (id != null) e.putString("id", id);
        e.commit();
    }
}
