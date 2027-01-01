# Cameras

NapReceiver works with cameras that offer a local stream (RTSP) with sound. This page lists
common cameras and what is known about them.

**Read this first:** only the cameras under "Tested" were tried with NapReceiver. Everything
else comes from the manufacturers' documentation and from reports of other projects (state:
December 2026). Firmware updates change things. Buy from a shop that takes the camera back, and
test picture, sound and the alarm before you rely on it.

How to prepare any camera: [Setting up a camera](camera-setup.md).

## What a camera needs

- A local RTSP stream that works without the manufacturer's cloud, with user name and password.
- **Sound in the stream.** NapReceiver monitors the sound. Supported are G.711 (A-law and
  µ-law), AAC and 16-bit linear PCM (L16). Opus does not work: the player library (Media3
  1.11.1) expects headers in the stream that cameras do not send, and monitoring does not start.
  With G.711 and AAC the app raises the alarm when the sound stops while the picture goes on;
  with other formats only when the whole stream stops (the app shows a hint after a long
  silence). With an AAC camera, run NapReceiver once for a few minutes in a quiet room: an
  outage there means that the camera stops sending in silence, and it would raise the alarm
  in every quiet night.
- Video as H.264. H.265 is not tested with a real camera yet. A stream whose key frames are IDR
  pictures should work for the sound. A stream whose key frames are CRA pictures (an open GOP)
  plays its sound but shows no picture, because the player library (Media3) does not count them
  as key frames (issue #280).
- Mains power. Battery cameras sleep and do not stream continuously.
- A bonus: ONVIF, which lets the app find the camera in the network.

## Tested

| Camera | Stream addresses | Notes |
|---|---|---|
| TP-Link Tapo C110 | `rtsp://USER:PASSWORD@ADDRESS:554/stream1` (high), `/stream2` (low) | Tested on a Pixel 10 with Android 17. H.264, sound G.711 A-law. Create the "camera account" in the Tapo app (camera → device settings → advanced settings → camera account; checked in the German app, the English labels may differ). Allows only a few viewers at once. Requesting sound alone does not work, so the picture is always transferred. The camera cuts off quiet sound itself, and its privacy mode cannot be told apart from a quiet room. |

## Should work, not tested

| Camera or line | How to switch the stream on | Stream addresses (port 554 unless noted) | Sound | To know |
|---|---|---|---|---|
| TP-Link Tapo, mains powered (C100, C200, C210, C220 and similar) | Tapo app: camera account | `/stream1`, `/stream2` | G.711 A-law (user reports) | Same family as the tested C110. ONVIF on port 2020. |
| Reolink E1 Pro, E1 Outdoor and other mains powered models | Reolink app: switch on RTSP | `/Preview_01_main`, `/Preview_01_sub` | AAC (documented by Reolink) | The plain E1 and all battery models need a Reolink hub or recorder. High-resolution models send H.265 on the main stream. |
| Dahua, Amcrest | Usually on; user of the camera | `/cam/realmonitor?channel=1&subtype=0` (high), `subtype=1` (low) | Not confirmed | Amcrest is hard to get in Europe. |
| Imou (Ranger, Cue) | Imou Life app | As Dahua | Not confirmed | Reports are mixed; one says the stream only starts after opening the Imou app. |
| Hikvision | Web page of the camera | `/Streaming/Channels/101` (high), `102` (low) | Not confirmed | A login problem with the player NapReceiver uses has been reported for some models. |
| EZVIZ | EZVIZ app: local live view, RTSP | `/h264/ch1/main/av_stream` | Not confirmed | Firmware updates have removed the stream on some models. |
| TP-Link VIGI | Web page of the camera or VIGI app | `/stream1`, `/stream2` | Not confirmed | Made for businesses. |
| Aqara Camera Hub G5 Pro | Aqara Home app | Port 8554: `/1080p`, `/360p` | Not confirmed | Other Aqara cameras are not confirmed. |
| UniFi Protect cameras | Per camera in the Protect console | Address shown by the console | Not confirmed | Needs a UniFi console. |

"Not confirmed" means: we found no reliable statement that the stream carries sound in a
supported format. Without sound NapReceiver cannot monitor.

## Do not work directly

| Camera | Why |
|---|---|
| Ring, Blink, Arlo | Cloud only, no local stream. |
| Google Nest | No local stream. |
| Xiaomi / Mi cameras | No local stream with the original firmware. |
| Wyze | The firmware with RTSP is no longer maintained. |
| Eufy indoor cameras | The stream is meant for recording to a network drive and, according to Eufy, only runs on events. Not suitable for continuous monitoring. |
| Most Tuya / Smart Life cameras | Cloud only; a few models have a switch for ONVIF/RTSP. |
| Philips Avent, Nanit, Owlet, Cubo and similar baby monitors | No usable local stream known. |
| Battery cameras of any brand | They sleep to save power. |

## A bridge for the rest: go2rtc

[go2rtc](https://github.com/AlexxIT/go2rtc) is a free program for a small home server. It can
fetch the stream of many cameras that NapReceiver cannot reach directly, convert sound formats
and pass one camera on to several viewers. NapReceiver then connects to go2rtc instead of the
camera.

## Encrypted streams (rtsps)

A few cameras can also send their stream encrypted, as RTSP over TLS. The address then begins
with `rtsps://` instead of `rtsp://`. NapReceiver supports this, but **nobody has tried it with a
real camera and NapReceiver yet**. The lists below say who offers it, not that it works. Without
rtsps a camera is not worse for NapReceiver; for most brands for the home we found no sign of it.

### What it protects, and what not

- With `rtsps://`, picture, sound and password are encrypted on their way through your network.
  With `rtsp://`, picture and sound are not.
- It does not protect the camera itself, and it is no reason to make the camera reachable from
  the internet.
- Cameras often show a certificate they made themselves. NapReceiver then shows its fingerprint at
  the first check, asks, and from then on connects only while the camera shows the same one. This
  helps only if it really was the camera that answered the first time. So do the first check at
  home in a network you trust, and compare the fingerprint if the camera's web page shows one.
- If the camera gets a new certificate, for example after a reset, NapReceiver does not connect
  until you accept the new one. While monitoring runs, that leads to the alarm.
- Searching for a camera and asking it for its streams is not encrypted. The password itself is not
  sent there.

### What NapReceiver needs

- The complete address with `rtsps://` and the port. Without a port NapReceiver uses 322, and many
  devices use another one.
- TLS 1.2 or 1.3, with picture and sound inside the same encrypted connection (RTP over TCP).
- **No SRTP.** SRTP encrypts picture and sound a second way, with keys of its own. NapReceiver
  does not support it. If the camera has a separate switch for SRTP, leave it off.
- NapReceiver writes `rtsp://` in its requests inside the encrypted connection. The test camera
  accepts that; whether every camera does is open. A camera that insists on `rtsps://` in these
  requests cannot be played, and that stays so until somebody reports such a camera.

### Tested with NapReceiver

| Camera | Port | Notes |
|---|---|---|
| Only our test camera, no real one | 8322 | The program [MediaMTX](https://github.com/bluenviron/mediamtx) 1.9.3 with a certificate it made itself, played by the app in an Android emulator. |

### Documented by the maker, not tested

| Camera or line | Switch in the camera | Port | Certificate | SRTP |
|---|---|---|---|---|
| TP-Link VIGI | Web page of the camera: Settings > Network Service > RTSP(S) > Enable RTSP over TLS (RTSPS) ([TP-Link](https://www.tp-link.com/us/support/faq/4623/)) | Not documented | Not documented | A separate switch. TP-Link warns that other players may then fail to play the stream ([manual](https://static.tp-link.com/upload/manual/2025/202502/20250207/1910013895_VIGI%20IPC%20Wired%20UG.pdf), section 4.2.4). |
| Dahua, some models | Web page of the camera: Security > A/V Encryption > Encrypted Transmission > RTSP over TLS ([manual, page 44](https://www.manualslib.com/manual/3744692/Dahua-Web-5-0.html)) | Not documented | Chosen from the certificates on the device ([manual of a recorder](https://www.manualslib.com/manual/3257879/Dahua-N41c1p.html?page=305)) | Not documented |
| ABUS IPCA52010 and related models | Web page of the camera, page "RTSP": activate TLS ([manual, page 89](https://manualslib.fr/manual/7081/Abus-Ipca52010.html?page=89)) | 555 | Not documented | Not documented |
| Axis, firmware 7.30 or newer on ARTPEC-5 or newer | Parameter `Network.RTSPS.Enabled` ([Axis](https://developer.axis.com/video-streaming-and-recording/srtp/reference/srtp-and-rtsps-reference/)) | 322 | Must be on the camera; may be self-signed | Axis describes rtsps together with SRTP. Whether it also works without is not documented, so it may not work with NapReceiver. |

"Not documented" means: we did not find it in the maker's documents we could read.

### Reported by other projects, not tested

| Camera or line | What is reported | Port | Certificate | SRTP |
|---|---|---|---|---|
| UniFi Protect cameras, through the UniFi console | The console shows an `rtsps://` address for each camera once its stream is switched on ([Home Assistant](https://www.home-assistant.io/integrations/unifiprotect), [Frigate](https://docs.frigate.video/configuration/camera_specific/)) | 7441 | Self-signed by default ([user report](https://community.home-assistant.io/t/unifi-protect-shouldnt-use-rtsps-by-default-if-verify-ssl-is-disabled/433205)) | Asked for by `?enableSrtp` at the end of the address. Remove that part: go2rtc, which does not support SRTP either, plays the stream [without it](https://github.com/AlexxIT/go2rtc/issues/2071). |

### Nothing found

- **Hikvision:** the [manual](https://assets.hikvision.com/prd/public/all/doc/sm000047176/UD28967B-D_Network-Camera_User-Manual_5.7.20_20241014.PDF)
  describes SRTP for certain models, which NapReceiver does not support, and no rtsps.
- **TP-Link Tapo:** [TP-Link](https://www.tp-link.com/us/support/faq/2680/) names only the plain
  port 554 and advises using it only in a trusted network.
- **Reolink, Amcrest, Annke, Imou, EZVIZ, Foscam, Eufy, Wyze, Aqara:** we found no statement of the
  maker that they offer rtsps. That does not prove that no model does.
- **Synology Surveillance Station** as a source for NapReceiver: the
  [specification](https://www.synology.com/dsm/7.4/software_spec/surveillance_station) names SRTP
  but not rtsps.

### Adding rtsps with a small home server

- **MediaMTX** can fetch the plain stream of a camera and offer it with `rtsps://`, on port 8322
  unless you change it ([how to](https://mediamtx.org/docs/features/rtsp-specific-features)). You
  make the certificate yourself. NapReceiver was tested with version 1.9.3 only, with a test
  picture and not with a camera behind it; newer versions name the settings differently.
- **go2rtc** can read `rtsps://` from a camera but
  [does not offer it itself](https://github.com/AlexxIT/go2rtc/issues/2197). Between go2rtc and
  NapReceiver the stream is not encrypted.
- Only the way from the server to the phone is encrypted then. The way from the camera to the
  server stays as it was. The server is also one more device that has to run all night.

## Tell us about your camera

If you have tried a camera, please open an issue with the model, the hardware version, the
firmware and what worked. If it offers `rtsps://`, please say whether that worked too, and on which
port. Do not include addresses, user names or passwords.
