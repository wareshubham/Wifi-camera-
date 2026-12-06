package org.localcam.trueviewconnect;

import java.util.UUID;
import org.json.JSONObject;

final class CameraRecord {
    String id = UUID.randomUUID().toString();
    String name = "", deviceId = "", onvif = "", rtsp = "", user = "", password = "", ptz = "", token = "";
    CameraRecord() {}
    CameraRecord(JSONObject j) {
        id = j.optString("id", id); name = j.optString("name"); deviceId = j.optString("deviceId");
        onvif = j.optString("onvif"); rtsp = j.optString("rtsp"); user = j.optString("user");
        password = j.optString("password"); ptz = j.optString("ptz"); token = j.optString("token");
    }
    JSONObject json() throws Exception {
        return new JSONObject().put("id", id).put("name", name).put("deviceId", deviceId)
            .put("onvif", onvif).put("rtsp", rtsp).put("user", user).put("password", password)
            .put("ptz", ptz).put("token", token);
    }
    CameraRecord copy() { try { return new CameraRecord(json()); } catch (Exception e) { throw new IllegalStateException(e); } }
}
