# Setting up a camera

NapReceiver plays the stream of a camera in your home network. It does not set the camera up
and does not control it. This page describes how to prepare a camera so that it works well and
stays private. The steps are the same for every brand; where to find a setting differs.

For brands and models see [Cameras](cameras.md).

## In short

1. Set the camera up with the app of its manufacturer and install all updates.
2. Switch on the local stream (RTSP) and give it its own user name and a strong password.
3. Give the camera a fixed address in your router.
4. Optional: block the camera's access to the internet in your router.
5. Add the camera in NapReceiver, start monitoring and try the alarm.

## Step by step

### 1. Set the camera up and update it

Use the manufacturer's app to connect the camera to your Wi-Fi. Install the firmware updates it
offers before you go on. Updates close security holes, and some cameras only offer the local
stream after an update.

Place the camera so that its microphone is close to the bed and nothing covers it. NapReceiver
monitors the sound, so the microphone matters more than the picture.

### 2. Switch on the local stream

Most cameras do not offer a local stream until you switch it on. Look in the manufacturer's app
for settings named "RTSP", "ONVIF", "camera account", "third-party" or "local access".

- Create the separate user name and password the camera asks for. This is not the account of
  the manufacturer's app.
- Use a long password that you use nowhere else. A password manager helps. Avoid the characters
  `@ : / ? #` if the camera has trouble with them; some do.
- Do not use this password for anything else. With an address that begins with `rtsp://` the local
  stream is not encrypted, so anybody in your home network could read it along. A few cameras also
  offer an encrypted stream: see [Encrypted streams (rtsps)](cameras.md#encrypted-streams-rtsps).

### 3. Give the camera a fixed address

NapReceiver finds the camera by its address in your network. Tell your router to always give
the camera the same address (often called "always assign the same IP address" or "DHCP
reservation"). Without this the address can change after a restart of the router.

### 4. Optional: block the camera's internet access

A camera in a child's room does not need the internet for NapReceiver. Many routers can block
single devices from the internet while they stay reachable at home. On a FRITZ!Box this is
Internet > Filters > Parental Controls, "Block" for the device (in German: „Internet“ →
„Filter“ → „Kindersicherung“, „Sperren“).

Before you do this, know the consequences:

- The manufacturer's app stops working away from home, and often at home too.
- The camera gets no more updates. Lift the block from time to time and update it.
- Some cameras need the internet for their clock. If the time in the picture is wrong, allow
  the camera to reach a time server (NTP) in your router. The project site explains why and
  how, with a FRITZ!Box as the example:
  [Camera without internet: keep the clock right](https://sanieldous.github.io/NapReceiver/camera-clock-without-internet.html).
- A few cameras stop streaming without their cloud. Watch the camera for a day after the block.

### 5. Add the camera in NapReceiver

1. Open NapReceiver and allow access to devices in your local network when Android asks.
2. Search for the camera or enter its address, user name and password.
3. Start monitoring. You should see the picture and hear the room.
4. Try the alarm once: pull the camera's power plug. After the grace period the phone must
   sound the alarm, even when it is muted.
5. Exempt NapReceiver from battery optimisation when the app asks. Otherwise Android may stop it
   during the night.

## Keeping it safe

- Never forward a port of the camera in your router and never make the stream reachable from
  the internet. With `rtsp://` the stream is unencrypted and protected only by the password. An
  [encrypted stream](cameras.md#encrypted-streams-rtsps) is no reason to do it either.
- Keep the camera in your own Wi-Fi, not in a shared or guest network that others use.
- Check for firmware updates every few months.
- A camera can fail in ways no app can notice in time. NapReceiver is not a medical device and
  does not replace supervision.

## If it does not work

- **No connection:** check address, user name and password, and that the local stream is switched
  on. Some cameras need the setting switched off and on again after a firmware update.
- **Picture but no sound:** switch on the microphone and audio recording in the manufacturer's
  app. Some cameras send no sound over the local stream at all; see [Cameras](cameras.md).
- **Connection refused now and then:** many cameras allow only one or two viewers at the same
  time. Close other apps and recorders that watch the same camera, or put
  [go2rtc](https://github.com/AlexxIT/go2rtc) in between.
- **A format is not supported:** go2rtc can convert the stream.
