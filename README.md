# iTv for Google TV

A sideloaded Google TV / Android TV app that plays live HLS channels from M3U playlists you
supply, full screen, and browses and plays video on demand from Apple CMS v10 sites. It is a
port of the Roku app iTv (Kotlin, Jetpack Compose, Media3): same tabs, same screens, same keys.

Status: it builds on GitHub Actions but has not been run on a TV yet. Expect rough edges.

## Install with only the TV

No computer is needed, only the TV, its remote and a network. Menu names differ a little between
brands and Android versions; the ones below are Google TV's.

1. On the TV, open the Play Store search, look for `Downloader` (by AFTVnews, orange icon) and
   install it.
2. Turn on Developer options: Settings > System > About, select `Android TV OS build` seven
   times, until it says you are a developer. Without this the next switch stays off.
3. Settings > Apps > Security & restrictions > Unknown sources (on some TVs `Install unknown
   apps`): switch `Downloader` on.
4. Open Downloader and allow its request to access files. In its address field type

   ```
   https://github.com/PeterHayu/google-tv-player/releases/latest/download/itv.apk
   ```

   and select Go. Capital and small letters matter in `itv.apk`.
5. When the download ends the TV asks whether to install iTv: select Install. If Play Protect
   warns that it does not know the developer, select `Install anyway` (under `More details` on
   some TVs).
6. Select Done, then Delete twice in Downloader: the downloaded file is no longer needed.
7. Open iTv from the TV's list of apps. It has no sources yet, so it asks for 资源链接 at once:
   type the link to a `sources.json` and select 下载. The app restarts with its channels and
   sites. The link is the one you got from whoever shared the app with you, or the one to your
   own file (see below). It is asked for once; later it can be changed in 设置 > 资源链接.

Typing a long link with the remote is slow. The Google TV app on a phone (the Google Home app on
some phones) has a remote with a keyboard: while the TV waits for text, paste the link there.

To update iTv, do steps 4 to 6 again. The new version installs over the old one and keeps your
sources, history and favourites.

### When it does not work

- Downloader says unknown sources are disabled, or its switch cannot be turned on: step 2 did
  not take. Do it again, then step 3.
- Downloader is not in the Play Store on your TV: copy `itv.apk` to a USB stick on a computer
  and open it on the TV with a file manager app, or install from a computer (below).
- Downloader shows an error or a web page and no install question: the address was mistyped.
- `App not installed`: an older iTv signed with another key is on the TV, one from the Actions
  tab or built by yourself. Uninstall it (Settings > Apps > iTv > Uninstall; its history and
  favourites go with it), then install again.
- `There was a problem parsing the package`: the download was cut short. Do step 4 again.
- The link box comes back with `下载失败，请检查链接和网络`: the TV got no answer from the link
  within 15 seconds. Check each character; capital and small letters matter. Open the same link
  in a phone's browser: it must show the text of the file, starting with `{`, and ask for no
  login.
- The link box comes back with `链接的内容不是 sources.json`: the link answers with a web page
  (for a gist, the page's address rather than its Raw link), or the file is not strict JSON, or
  it has neither `playlists` nor `vod`.
- The link box was closed with 取消: it opens again the next time the app starts, and any time
  from 设置 > 资源链接.
- 频道 still shows `未配置播放列表` or `频道列表下载失败` after the restart: the file has no playlist
  the TV can reach. Correct the file where it is kept, then press OK on 设置's `重新下载`.

## Install from a computer

For a TV on the same network as a computer. Nothing is typed on the TV and no link is needed:
the computer installs the app and copies your `sources.json` onto the TV, with `adb`.

1. Get `adb` on the computer. On a Mac with Homebrew: `brew install --cask android-platform-tools`.
   On Windows or Linux: download Google's `SDK Platform-Tools`, unzip it and run the commands
   below from its folder.
2. Download `itv.apk` from the repository's Releases page, and have your `sources.json` in the
   same folder.
3. On the TV, turn on Developer options: Settings > System > About, select `Android TV OS build`
   seven times. Then in Settings > System > Developer options turn on USB debugging.
4. Find the TV's address: Settings > Network & Internet, select the connected network and read
   `IP address`.
5. On the computer, connect and install. Allow the debugging prompt on the TV the first time.

   ```sh
   adb connect <tv-ip>
   adb install -r itv.apk
   ```

6. Open iTv once on the TV, so that its folder exists, and select 取消 in the box that asks for
   a link.
7. Copy the list and restart the app:

   ```sh
   adb push sources.json /sdcard/Android/data/io.github.peterhayu.itv/files/sources.json
   adb shell am force-stop io.github.peterhayu.itv
   ```

   Open iTv again: it starts with your channels and sites.

To update the app, do step 5 again with the new `itv.apk`. To change the list, do step 7 again.

## sources.json

```json
{
  "playlists": ["<your M3U playlist URL>"],
  "favorites": [],
  "blockedHosts": [],
  "vod": [],
  "domainRules": []
}
```

- `playlists`: M3U playlist URLs (`http://` or `https://`), downloaded in parallel at start-up.
- `favorites`: channel keys to show, in this order. Empty means show every channel.
  A key is not the name on screen: `cctv-1`, `cctv-5+`, `cctv-4k`, `ws-湖南卫视`,
  `hk-凤凰中文`, `tw-TVBS 新闻台`, and `o-` plus the lower-cased name for a channel the
  rules do not know (`o-some random tv`). Keys are case-sensitive; if none matches,
  every channel is shown. On the TV, 设置's `频道　全部` shows every channel anyway.
- `blockedHosts`: domains whose stream lines are dropped.
- `vod`: Apple CMS v10 sites (`{ "name", "url", "group" }`; `"enabled": false` turns one off).
- `domainRules`: `{ "from", "to" }` replacements for old picture and player domains.

The file must be strict JSON: double quotes, no comments, no trailing commas.

The `sources.json` inside the APK is an empty sample: 频道 shows `未配置播放列表` and the video
on demand tabs `未配置资源站`. Yours reaches the TV in one of two ways. Both write the same file,
so the one used last wins; a missing or invalid file is ignored and the empty sample is used.

### By link

Keep the file anywhere that answers with its text and asks for no login, then type that address
in the box the app opens at its first start, or later in 设置 > 资源链接 (`https://` may be left
out). The app downloads it, checks that it is a list of sources, keeps it and restarts. It is
not downloaded again on its own: after changing the file, press OK on 设置's `重新下载`.

A GitHub gist works. Create a secret gist holding `sources.json` and use this address, with your
user name and the gist's id from its page address:

```
https://gist.github.com/<user>/<gist id>/raw
```

It always answers with the latest version, a few minutes after an edit. The address behind the
gist's Raw button holds one version for ever, so do not use that one. A secret gist is unlisted,
not private: anyone who has the address can read it.

The address is long. A link shortener that answers with a plain redirect gives one short enough
for a remote: the app follows up to five redirects.

### From a computer

Steps 6 and 7 of "Install from a computer" above. They can be done again at any time to replace
the list.

## Remote keys

A menu across the top holds the tabs 频道 首页 电影 电视剧 综艺 动漫 短剧 体育 搜索 历史 设置. The app
opens on the tab entered last (频道 the first time). A long press of OK (or MENU or `*`, on a remote
that has one) does what the Roku remote's `*` key does.

- In the menu: Left / Right move between the tabs; OK or Down open the tab. 频道 hides the menu
  again; leaving 频道 stops the stream, coming back tunes the channel again. Back twice within
  2 seconds exits the app. In any other tab, Up (from its top row) or Back goes to the menu.
- 频道 (full screen): Up / Down change channel, Left / Right change line (stream source), OK
  opens the channel list on the current group (全部 央视 卫视 港澳 台湾 其他, then 设置), a long
  press of OK opens a menu over the picture (`这条线路在播广告，换一条`, `显示频道信息`), number
  keys type a channel number (up to 3 digits, tuned 1.5 seconds after the last one or at once on
  OK), Back shows the menu over the picture, which plays on.
- 首页 and the kind tabs: the arrows move between the banner, the chips and the cards, OK opens
  one. A Douban title is looked up on the sites first (Back cancels).
- Detail page: OK on 播放, Down to the episodes, Right to 收藏; number keys type an episode
  number. Back closes it.
- Player: OK or Play/Pause pauses and resumes; Left / Right seek 10 seconds back / forward (held:
  they keep stepping), and so do Rewind / Fast-forward; a bar with the position and the length
  shows while paused or seeking. Up or Down open the player menu (下一集 上一集 选集 倍速, the
  intro and outro skips). Back closes the player where you are.
- 搜索: type a title by pinyin on the key grid, Up to the candidates, Right to the results.
- 历史: Left / Right switch 观看历史 and 我的收藏; a long press of OK on a card opens a menu to
  delete it or clear the list.
- 设置: Up / Down move, OK switches a row (on 资源链接 it asks for the link to `sources.json`),
  Left / Right change 默认片头 and 默认片尾.

## Build locally

With JDK 17, the Android SDK (platform 34) and Gradle 8.9, run `gradle assembleDebug`; the APK
is `app/build/outputs/apk/debug/app-debug.apk`. Or open the folder in Android Studio.

Every push to `main` and every pull request also builds this debug APK on GitHub Actions
(artifact `itv-debug-apk` of the `build` run). A debug APK is signed with a key of the machine
that built it, so it does not install over a release, nor a release over it.

## Releases

Pushing a tag `vMAJOR.MINOR.PATCH` publishes that version: the `release` workflow builds the
release APK, signs it and attaches it to a new GitHub Release as `itv.apk`.

```sh
git tag v1.0.2
git push origin v1.0.2
```

Each tag must be higher than the last: Android installs an APK over an older one only.

The workflow needs two Actions secrets: `SIGNING_KEYSTORE_B64`, a PKCS12 keystore in base64
whose key has the alias `itv`, and `SIGNING_STORE_PASSWORD`. Keep a copy of the keystore and its
password outside GitHub, which never shows a secret again. If the key is lost, no later version
installs over the ones already on TVs: everyone has to uninstall first.
