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
  µ-law), AAC and Opus.
- Video as H.264. H.265 is supported by the player but less tested.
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

## Tell us about your camera

If you have tried a camera, please open an issue with the model, the hardware version, the
firmware and what worked. Do not include addresses, user names or passwords.

<!-- Trial for #156, do not merge. -->
