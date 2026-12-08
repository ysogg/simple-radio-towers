# Simple Radio Towers

A radio plugin for Minecraft versions **26.1.x, 26.2 and 26.3**.

Build a tower out of bars and lightning rods, connect it to a radio with coax cable, and talk or broadcast music to other radios on the same frequency. 
Signal quality and distance depends on tower height, antenna type, and obstructions.

**REQUIRED:** Audio plays through **[Simple Voice Chat](https://modrinth.com/plugin/simple-voice-chat)** (server plugin + client mod). Radios will be silent without it.

## Items

Shaped craftingrecipes (`radios.recipes-enabled` in the config). Players unlock them in the recipe book automatically on join. Any type of lightning rod works.

**Radio** (a player head)

```
[   ] [ L ] [   ]     L = lightning rod
[ C ] [ N ] [ C ]     C = copper ingot
[ I ] [ R ] [ I ]     N = note block
                      I = iron ingot
                      R = redstone
```

**Coax Cable** (makes 2)

```
[ C ] [ L ]           C = copper ingot
[ L ] [ B ]           L = lead
                      B = black dye
```

**Portable Radio**

```
[   ] [ L ] [   ]     L = lightning rod
[ I ] [ N ] [ I ]     I = iron ingot
[ I ] [ R ] [ C ]     N = note block
                      R = redstone
                      C = copper ingot
```

## Building a tower

The **mast** is a straight vertical column of **iron bars, copper bars, chains** (any oxidation, waxed or not), **walls or fences**. Then you add one of two antennas.

**Vertical dipole**: two upright lightning rods stacked on the top of the mast. Same strength in every direction.
This is the easier tower to make and is good for general broadcasts.

```
   |  <- lightning rod
   |  <- lightning rod
   #
   #  <- bars / chain / wall / fence
   #
```

**Yagi**: a horizontal **boom** of mast blocks on the mast, with perpendicular **elements** made of lightning rods. 
It focuses the beam in one direction. This antenna is used to increase gain in a specific direction.

- **Elements** are lightning rods laid across the boom, flat or upright, with the same number of rods on each side of the boom. Leave gaps between them if you like.
- **Taper:** the widest element at the back is the reflector, and the rest get shorter toward the front. The yagi beams toward the short end. Elements that taper steadily get a small bonus.
- **Mounting:** the boom can hang off one side of the mast (`#======`), or the mast can go through its middle (`===#===`). The mast may carry on above the boom.
- **Equal widths:** on an end-mounted boom with all elements the same width, it beams the way the boom sticks out. On a center-mounted boom it needs the taper to know which way to point.
- **Directors:** it needs at least 3 elements to beam. With fewer, it has no directors and gets no forward gain. As such, it's weaker than the vertical dipole, and it only hears along its boom (front to back) with nothing from the sides. A yagi with no elements behaves the same. 


**Info:** the radio's panel and `/radio info` tell you if an element is lopsided or if the widths don't taper.

Seen from above, an end-mounted and a center-mounted 5-element yagi, both beaming east:

```
 |                              |
 |  |                           |  |
 |  |  |  |  |                  |  |  |  |  |
 #==|==|==|==|==            ====|==|==#==|==|====
 |  |  |  |  |                  |  |  |  |  |
 |  |                           |  |
 |                              |
 back ---------> front (east)   back ---------> front (east)
```

Once you have an **antenna** built **connect** it to a **radio** with a **coax cable**. Right-click any block of the mast, then right-click the radio (or the radio then any block of the mast) and it will connect a line between the two points.
The cable can be up to 40 blocks long but a longer cable introduces signal loss (0.3% per block by default).

Shift-click the antenna button in the radio's panel to unplug it.

## Range model

For a link from tower A to tower B:

```
reach = (term(A) + term(B)) x gain(A toward B) x gain(B toward A) x coax loss x obstruction x rain
term  = horizon-factor (55.2) x sqrt(height + 0.25 x height of the base above sea level)
signal = 1 - (distance / reach)^2
```

- **Height** follows the radio-horizon rule: four times the height gives twice the reach. Two 16-block dipole towers reach about 442 blocks, and two 36-block towers about 662. A tower on a hilltop gets part of its altitude counted too.
- A **yagi** with N elements has a forward gain of `1 + 0.25 x N` (3 elements: 1.75x), times 1.15 when the elements taper, and a backward gain of 0.35. More elements and a longer boom make the beam narrower. Two tapered 3-element yagis pointed at each other reach about 4x as far as dipoles.
- A **yagi without directors** has a gain of 0.8 straight along its boom (both ways), falling to nothing side-on.
- **Obstruction**: the straight line between the two antennas is walked block by block against the world's heightmaps. Every block of ground or buildings it passes through costs about 3% of the reach, and leaves cost less. A hill or mountain in the way blocks the link. Chunks along the path that aren't loaded are read in the background, without generating anything.
- **Rain** costs 2% of the reach while it's raining.
- A radio with **no antenna** still reaches about 16 blocks to another antenna-less radio.
- Weak signals sound weak: hiss grows as the signal fades, and near the edge of range the audio drops out. When a transmission ends you hear a short burst of squelch static.

`/radio info` shows every link the radio hears: distance, reach, obstruction and antenna gains.

## Using a radio

Right-click a radio to open its panel:

- **Tune** with the -1 / -0.1 / +0.1 / +1 MHz buttons, or click the frequency to type one in. The band is 87.5-108.0 MHz by default.
- **Microphone**: when it's on, every player talking (with voice chat) within 4 blocks of the radio goes out on its frequency. Two radios with their mics on make a two-way link, like a pair of portable radios.
- **Relay**: when it's on, the radio re-sends everything it hears on its frequency, so stations too far apart to hear each other can talk through it. A single can hop through multiple relay stations but each hop multiplies the signal strength so weak links propagate bad signals down the chain. Relay paths show in **Signal** and `/radio info` as "via <relay>".
- **Speaker volume**, from 0 to 200%. Each player can also adjust a **Radios** slider in their voice chat settings.
- **Signal** lists who you can hear and how well. Click it to scan the whole band for stations that are on the air, then click a result to tune to it.
- **Music**: click *Add music* and paste a link, or type words to search YouTube. The radio broadcasts the queue on its frequency, and you can pause, skip, loop or clear it. The queue survives restarts.

Supported links:
- **YouTube** videos, playlists and YouTube Music.
- **Spotify** tracks, albums and playlists. The plugin attempts to match songs on YouTube so it may not work as well as direct YouTube links.
- **SoundCloud, Bandcamp, Vimeo, Twitch**, and direct links to audio files or internet radio streams.

Received audio has a slight effect (increased by the signal degradation) applied to it while music from a radio's own speaker is clear.

## Portable radios

A portable radio is one that stays in your inventory and plays while it's in either hand. Right-click while holding to open its GUI. Holding shift allows you to transmit your voice.

- **Talking:** by default it's **push-to-talk**: hold sneak and speak (your voice chat mic has to be on as usual). The panel can switch it to **open mic** or **receive only**.
- **Listening:** what it receives plays straight into the holder's ears. Players within a few blocks hear it too (`portable-radio.speaker-range`).
- **Range:** it counts as a small 3-block aerial at your eyes (`portable-radio.antenna-height`), with the same hill-top bonus and obstruction rules as towers. Two portable radios on open flat ground reach about 191 blocks; portable radio to a 16-block dipole tower, about 316. Climb a hill to reach further. Indoors or underground, the walls get in the way.
- **Status:** while you hold it, the bar above the hotbar shows the frequency and whether you're transmitting or who you're hearing (with signal strength). `portable-radio.action-bar` turns this off.
- **Panel** (right-click while holding it):
  - tuning buttons, or click the frequency to type one in
  - mic mode and volume
  - an estimate of its range
  - the same **Signal** button as a radio: it lists who you can hear on your frequency with signal bars, and clicking it **scans the whole band** and lists in chat every station in reach on any frequency, without retuning, marked `[Tower]`, `[Relay]`, `[Radio]` or `[Portable]`. Each shows whether it is on the air or quiet; click a result to tune to it.
- **Item:** its settings (frequency, volume, mic mode) are stored on the item, so it keeps them when stored or handed to someone else. Rename it in an anvil to set its call sign; otherwise others see it as "<your name>'s portable radio". It can't be placed as a block.
- **Scans:** a station shows as "on the air" for 15 seconds after it last transmitted. A portable radio only appears while it is held.

## Commands

`/radio` (aliases `/radios`, `/srt`) acts on the radio you're looking at, or else the one you used last:

`menu`, `info`, `freq <MHz>`, `mic [on|off]`, `relay [on|off]`, `volume <0-200>`, `play <link|search>`, `skip`, `pause`, `stop`, `loop`, `queue`, `scan`.
Admins also get `give <player> <radio|coax|portable> [n]` and `reload`.

`/portable` (aliases `/portableradio`, `/pr`) acts on the portable radio in your hand: `menu` (the default), `freq <MHz>`, `mode <ptt|open|off>`, `volume <0-200>`, `scan`, `info`.

Permissions: `radiotowers.use` (everyone) and `radiotowers.admin` (op). Admins can change anyone's radios even when `only-owner-can-configure` is on, and ignore `max-per-player`.

---

## Keeping YouTube working

YouTube regularly changes what it lets non-browser players do, and that breaks playback from time to time. The
plugin plays YouTube through [lavalink-devs/youtube-source](https://github.com/lavalink-devs/youtube-source), which
is built into the jar. Fixes are usually fast but you may need to do:

- **a config change** (which YouTube "clients" to use), which needs only a restart, or
- **a newer youtube-source build**, which needs the plugin rebuilt (a single command, below).


### Debug

| You see | Try, in order |
|---|---|
| Every video fails, with errors like `400`, `requires login` or `All clients failed` | Update youtube-source |
| Some videos fail with `403` (often major-label music) | Update youtube-source, then sign in |
| `Sign in to confirm you're not a bot` | Sign in (common on data-centre hosts) |
| Playlists say `Could not find tracks from playlist` | Make sure `ANDROID_VR` is in `clients`, then update |
| Searches find nothing | Make sure `MUSIC` and `WEB` come before `IOS` in `clients` |
| `Must find sig function` | Use clients that don't need it (IOS), or set `remote-cipher.url` |

### Updating youtube-source

You need JDK 25+ and this source folder.

1. **Pick a version.**
   - **A release**, from the [releases page](https://github.com/lavalink-devs/youtube-source/releases), e.g. `1.18.3`. Prefer this when one has the fix you need.
   - **A snapshot**: any commit on the [`main` branch](https://github.com/lavalink-devs/youtube-source/commits/main). The version is the commit's **full** 40-character SHA plus `-SNAPSHOT`, e.g. `e41dd95f8bd134b51e75080fb28cc805fecb431a-SNAPSHOT`. Use this when a fix has been merged but not released. Published snapshots are listed in [maven.lavalink.dev/snapshots](https://maven.lavalink.dev/#/snapshots/dev/lavalink/youtube/common).
   - Its [issues](https://github.com/lavalink-devs/youtube-source/issues) and the client table in its README say which clients currently work.
2. **Build with it.** Either pass the version on the command line:
   ```
   ./gradlew build -PyoutubeSource=1.18.3
   ```
   or set `youtubeSource=` in `gradle.properties` and run `./gradlew build`. The snapshot repository is already set up, so both kinds of version work.
3. **Install it.** Replace the jar in your server's `plugins` folder with `build/libs/simple-radio-towers-<version>.jar` and restart. Check that the startup line shows the new version.
4. **Test it** with: an ordinary video, a major-label music video, a playlist link, and a typed search in "Add music".
5. **Adjust clients if needed.** If the new version's notes recommend different clients, change `media.youtube.clients` in `config.yml`. That needs a restart, not a rebuild.

Your `config.yml` doesn't need to change when you update. Leaving `clients: []` uses the plugin's built-in default list.

### Choosing clients

`media.youtube.clients` is an ordered list. Each kind of request goes to the clients in that order until one succeeds. As of November 2026:

| Client | Searches | Loads videos | Loads playlists | Plays audio | Notes |
|---|---|---|---|---|---|
| `MUSIC` | `ytmsearch:` | no | no | no | YouTube Music search |
| `WEB` | `ytsearch:` | yes | no | no | Only gets SABR streams, which it can't play |
| `IOS` | returns nothing | yes | no | **yes** | Plays label music too; links aren't scrambled |
| `ANDROID_VR` | | yes | **yes** | no ("requires login") | |
| `MWEB` | | yes | no | some | 403 on label music; needs `remote-cipher` |
| `TV` | | no | no | only when signed in | Added automatically when you sign in |
| `WEB_EMBEDDED`, `ANDROID`, `ANDROID_MUSIC` | | | | no | |

The default is `MUSIC, WEB, IOS, ANDROID_VR`. Put clients that search well first, because a client that returns empty search results (like IOS) stops the search there.

## Building from source

Requires JDK 25+.

```
./gradlew build          # -> build/libs/simple-radio-towers-<version>.jar
./gradlew runServer      # test server (26.3 by default, -PmcVersion=26.1.2 etc.), with Simple Voice Chat
```
