# Jellyfin, Plex, Emby, and Silo

Each profile can connect its own account on a media server. Its libraries then appear next to your add-ons:

- **Browse and search.** Each library gets a row on Home and in Discover, and search includes it.
- **Play.** A movie or episode that is on the server lists the server as a source, after the add-on sources. Titles the server could not match to IMDb stay in the library rows and play from there.
- **Sync.** Watched state and resume positions sync both ways.

## Order of sources

Sources from media servers come after those of your add-ons, both in the list and when conduit picks one itself. They come first when:

- **List before add-ons** is on next to the server in Settings. This also moves its library rows up.
- You picked a media server's source for that movie or show before. Picking an add-on's source again moves them back. A source that conduit picked itself, such as after another one failed, does not count.

When a media server's source fails, conduit tries other add-ons and servers before the same server's other qualities, because the server itself is probably out of reach.

## Connect a server

Open **Settings > Integrations** in the web, desktop, or phone app. The profile then has the libraries on every device. TVs cannot connect a server themselves, but show what the profile has.

- **Jellyfin, Emby, and Silo** take the server's address, a user name, and a password. Conduit uses the password once to sign in and does not keep it.
- **Plex** shows a code to enter at [plex.tv/link](https://plex.tv/link). With a Plex Home, choose who the profile is for, then the server and how to reach it.
- **Silo** works through its Jellyfin-compatible API, which has its own port, `8096` by default. If the Silo account has several profiles, enter the user name as `user#profile`.

Videos go straight from the media server to the device that plays them, so both the conduit server and your devices must reach the address you enter. An address on your home network stops working when you are away. Browsers do not play `http://` videos on an `https://` page, so the web app needs a media server with HTTPS there. The other apps play both. On Android, only videos from an `https://` address can be downloaded.

## Quality

The source with a resolution in its name, like **Jellyfin 1080p**, plays the original file. Jellyfin and Emby also offer versions that the server converts while you watch:

- **Auto** goes up to 1080p and down to 240p as your connection changes.
- **1080p**, **720p**, **480p**, **360p**, and **240p** stay at that quality. Only those below the original are listed.

Choose one before you play, or switch during playback, under **Quality** in the web app, **Sources** on phones and TVs, and the source's name at the top on desktop. The next episode keeps your choice.

- The desktop app cannot change quality during playback, so Auto stays at 720p there. So do phones and TVs while they play with mpv.
- Converted versions have stereo sound and the main audio track only.
- They are missing when the server does not let the account convert video. Converting takes processing power on the media server.
- Subtitles made of images, such as PGS and VobSub, show in the original in the apps. In a browser and in converted versions, picking them makes Jellyfin or Emby draw them into the video. It loads again at the same position, at the quality you chose, or up to 1080p from the original. Turning them off or picking others goes back.
- Drawing them in takes more processing power than sending the original. Conduit never picks them by itself, and lists them after the text subtitles in the same language.

## What syncs

Conduit sends changes as you watch and checks the server for its changes every 2 minutes. Marking something unwatched on the server can take up to 30 minutes to arrive, or use **Sync now**. The most recent change wins.

Connecting imports what the server knows. What you watched in conduit before that is not sent to it.

Turn off **Sync progress** next to the server to keep the two apart. Its libraries still play. Turning it on again starts over, as if you had just connected.

## When the server is offline

Add-ons keep working and do not wait for it. Its titles can still be browsed but not played, unless the conduit server restarted in between. Progress from the meantime is sent when the server is back, with the same exception.

## Privacy

The sign-in is encrypted with `ADDON_ENCRYPTION_KEY` and left out of [profile exports](portable-profile-format.md) and logs. Profiles that share their add-ons do not share their media servers.

To play a video, apps receive a link that contains the media server's token. [Casting](casting.md) sends that link to the TV. Whoever has the link can do on the media server what the account you connected can, until the token is revoked. Connect an account without administrator rights, and do not share the links.

**Disconnect** removes the libraries and the sign-in from the profile. Nothing on the media server is deleted. Unfinished titles that only this server has leave Continue Watching, and come back if you connect it again.

With an [age limit](age-limits.md), titles without an IMDb id stay hidden, because they have no known rating.
