package org.opennvr.android.tv;

import org.json.JSONObject;

/** A camera as the list endpoint describes it. */
final class Camera {
    final int id;
    final String name;
    final String location;
    /** Null when the server does not know yet; that is not "offline". */
    final Boolean online;

    Camera(JSONObject o) {
        id = o.optInt("id");
        String n = o.optString("name", "");
        name = n.isEmpty() ? "Camera " + id : n;
        location = o.isNull("location") ? "" : o.optString("location", "");
        online = o.isNull("live_online") ? null : o.optBoolean("live_online");
    }

    boolean offline() {
        return online != null && !online;
    }
}
