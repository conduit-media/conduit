# Casting

Play a video on a TV from the mobile app. Tap the Cast
button in the player and choose a device.

The video moves over at its current position. The phone becomes the remote, and
progress, the queue, and the next episode keep working. **Disconnect** brings
the video back to the phone where the TV left it. Closing the player stops the
TV, so Back keeps the mini player while you cast.

Live channels join at the live edge on the TV, and again on the phone when they
return.

## Which devices work

| From                     | Google Cast | AirPlay |
| ------------------------ | ----------- | ------- |
| Android phone or tablet  | Yes         | No      |
| iPhone or iPad           | Yes         | Yes     |
| Android TV, desktop, web | No          | No      |

Google Cast covers Chromecast, Google TV, and TVs with Cast built in. The phone
and the TV must be on the same network, and the network must let devices find
each other. Many guest networks do not.

**Not yet tested on real devices.** Casting has been tested against a simulated
Cast device on an Android emulator. It has not been tested on a real TV, and the
iOS side has not been run at all.

## Which sources work

The TV opens the source itself. Conduit does not relay or convert it.

| Source                                    | Google Cast       | AirPlay |
| ----------------------------------------- | ----------------- | ------- |
| MP4, HLS                                  | Yes               | Yes     |
| WebM, DASH                                | Yes               | No      |
| MKV                                       | Depends on the TV | No      |
| AVI, WMV, FLV, MPEG, ISO                  | No                | No      |
| Torrents and downloads                    | No                | No      |
| Sources that need special request headers | No                | No      |
| Sources on the phone itself (`localhost`) | No                | No      |

The codec inside the file matters too. H.264 with AAC plays almost everywhere.
HEVC, AV1, Dolby Vision, AC-3, and DTS depend on the TV. HLS and DASH must also
allow other sites to load them (CORS), which not every server does.

Conduit says why it cannot cast a source and keeps playing it on the phone. If
the TV refuses a source, the video also returns to the phone.

## Limits

- You cannot choose subtitles or audio tracks while casting.
- Change the volume with the TV's remote.
- Casting is off during a [watch party](watch-parties.md).
- To stop AirPlay, choose the iPhone or iPad in the AirPlay list.
- While an iPhone or iPad is locked, a TV using Google Cast plays on, but the
  next episode waits until you open the app.

## Privacy

Casting sends the source link, title, and poster to the TV. Some source links
contain a token from your add-on or debrid service. Other apps on your network
that can control the TV may be able to read what it plays.

Cast devices identify themselves with a certificate they made, which Conduit
cannot verify. Only cast on a network you trust.

Conduit looks for devices only while the Cast panel is open.
