package az.monitorlink.common;

/** The UDP announcement with which an idle monitor makes itself visible to phones. */
public final class Beacon {
    private static final int MAGIC = 0x4d4c4231; // "MLB1"

    public final String id;
    public final String name;
    public final int port;

    public Beacon(String id, String name, int port) {
        this.id = id;
        this.name = name;
        this.port = port;
    }

    public byte[] encode() {
        return new Out().i32(MAGIC).u16(port).raw(Link.unhex(id)).str(name).done();
    }

    /** Returns null when the datagram is not ours. */
    public static Beacon decode(byte[] data, int len) {
        try {
            byte[] b = new byte[len];
            System.arraycopy(data, 0, b, 0, len);
            In in = new In(b);
            if (in.i32() != MAGIC) return null;
            int port = in.u16();
            String id = Link.hex(in.raw(16));
            return new Beacon(id, in.str(), port);
        } catch (RuntimeException e) {
            return null;
        }
    }
}
