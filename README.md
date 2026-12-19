# وصلة (Wasla)

Casts a video from the phone to a DLNA TV on the same Wi-Fi, with a choice of where the
sound comes out: the TV, or the phone (headphones).

- Phone picks the file, finds renderers by SSDP (MediaRenderer), drives the TV over
  AVTransport/RenderingControl.
- The app serves the file to the TV over HTTP with full Range support, inside a foreground
  service with a Wi-Fi lock, so playback does not stall when the screen goes off.
- Phone-audio mode mutes the TV (RenderingControl) and plays the same file's audio locally,
  started from the TV's own reported position and kept in step by polling it once a second.
- Manual sync in whole seconds, both directions.
