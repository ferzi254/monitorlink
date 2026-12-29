package az.monitorlink.common;

import java.util.UUID;

/** Constants shared by the phone (sender) and the monitor (receiver). */
public final class Proto {
    private Proto() {}

    public static final int VERSION = 2;

    public static final int TCP_PORT = 47800;
    public static final int UDP_PORT = 47801;
    public static final UUID BT_UUID = UUID.fromString("6f2b1c7e-3a54-4d0b-9c1e-5a7d21e04b90");

    /** Android Open Accessory identity; must match telefon/res/xml/accessory_filter.xml. */
    public static final String AOA_MANUFACTURER = "MonitorLink";
    public static final String AOA_MODEL = "Ekran";
    public static final String AOA_VERSION = "1.0";

    // Handshake (plain text frames)
    public static final int PAD = 0;
    public static final int HELLO = 1;
    public static final int HAVE_KEY = 2;
    public static final int PROOF = 3;
    public static final int REJECT = 4;
    public static final int BIND = 7;
    public static final int REVEAL = 8;

    // Session, both directions
    public static final int PING = 5;
    public static final int BYE = 6;

    // Phone -> monitor
    public static final int VIDEO_CONFIG = 10;
    public static final int VIDEO = 11;
    public static final int AUDIO_CONFIG = 12;
    public static final int AUDIO = 13;
    public static final int PHONE_STATUS = 14;
    public static final int APPS = 15;
    public static final int APP_ICON = 16;
    public static final int WIFI_OFFER = 17;
    public static final int WIFI_CANCEL = 18;
    /** A sentence for the user, shown on the monitor for a moment. */
    public static final int NOTICE = 19;

    // Monitor -> phone
    public static final int INFO = 30;
    public static final int TOUCH = 31;
    public static final int KEY = 32;
    public static final int APPS_REQ = 33;
    public static final int LAUNCH = 34;
    public static final int KEYFRAME_REQ = 35;

    public static final int KEY_BACK = 1;
    public static final int KEY_HOME = 2;
    public static final int KEY_RECENTS = 3;
    public static final int KEY_NOTIFICATIONS = 4;

    /** PHONE_STATUS flags. */
    public static final int STATUS_CONTROL = 1;
    public static final int STATUS_AUDIO = 2;
    /** The monitor has a display of its own; the phone's screen is not shown. */
    public static final int STATUS_OWN = 4;

    // Phone application <-> its helper process (telefon ShellMain), never sent to a monitor
    public static final int H_VIDEO = 60;
    public static final int H_JPEG = 61;
    public static final int H_JPEG_WANT = 62;
    public static final int H_JPEG_FRAME = 63;
    public static final int H_SIZE = 64;
    public static final int H_AUDIO = 65;
    public static final int H_SLOW = 66;
    public static final int H_STOP = 67;
    public static final int H_ERROR = 68;

    /** BYE reasons. */
    public static final String BYE_USER = "user";
    public static final String BYE_REPLACED = "replaced";
}
