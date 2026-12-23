# Headlamp

A fast, native way to watch [Spelunkr.tv](https://spelunkr.tv) on low-powered Android TVs and Fire TVs.

**Unofficial.** Headlamp is a fan project and a tribute. It is not made or endorsed by Spelunkr or the Internet Archive.

- Channels and schedule by [Spelunkr.tv](https://spelunkr.tv), which is one person's work. [Tip them here](https://ko-fi.com/spelunkrtv).
- Videos from the [Internet Archive](https://archive.org), a non-profit library. [Donate here](https://archive.org/donate).

## Why

Spelunkr's own TV app is its website, full screen. On a budget TV that can be slow to respond. Headlamp draws the guide natively and plays video with Android's own player, with no web browser inside.

## Status

Early, but working on the TV it was built for: a TCL 50Q550F (Fire OS 8, 1.8 GB of memory).

- A guide for every channel, driven by the remote
- Video that joins each programme part-way through, as broadcast
- The channels either side kept ready, so flipping is quick

The schedule engine works out what is on each channel at any moment. It is written in Rust and is **not in this repository yet**: it follows the rules in Spelunkr's site code, so it will be published only if Spelunkr's creator is happy with that. Until then the code here does not make a working app on its own.

## Remote

| Button | In the guide | While watching |
|---|---|---|
| Up / Down | Choose a channel | Change channel |
| Left / Right | Look earlier or later | Show what's on |
| Select | Watch | Back to the guide |
| Menu | About and credits | Back to the guide |
| Back | Exit | Back to the guide |
| Play/Pause | Pause | Pause |

## Credits

Lettering is [VT323](https://fonts.google.com/specimen/VT323) by Peter Hull, under the SIL Open Font License.
