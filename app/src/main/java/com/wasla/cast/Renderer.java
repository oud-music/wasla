package com.wasla.cast;

/** One DLNA media renderer found on the LAN. */
public class Renderer {
    public String friendlyName = "TV";
    public String modelName = "";
    public String location = "";
    public String avControl = null;
    public String avType = "urn:schemas-upnp-org:service:AVTransport:1";
    public String rcControl = null;
    public String rcType = "urn:schemas-upnp-org:service:RenderingControl:1";
    public String cmControl = null;
    public String cmType = "urn:schemas-upnp-org:service:ConnectionManager:1";

    @Override
    public String toString() {
        if (modelName != null && !modelName.isEmpty() && !modelName.equalsIgnoreCase(friendlyName)) {
            return friendlyName + " · " + modelName;
        }
        return friendlyName;
    }
}
