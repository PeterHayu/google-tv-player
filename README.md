# iTv for Google TV

A sideloaded Google TV / Android TV app that plays live HLS channels from M3U playlists you
supply, full screen, and browses and plays video on demand from Apple CMS v10 sites. It is a
port of the Roku app iTv (Kotlin, Jetpack Compose, Media3): same tabs, same screens, same keys.

Status: it builds on GitHub Actions but has not been run on a TV yet. Expect rough edges.

## Get the APK

Every push to `main` builds a debug APK on GitHub Actions. Open the repository's Actions tab, pick the
latest green `build` run and download its `itv-debug-apk` artifact, a zip holding `app-debug.apk`.

## Install on the TV

1. Developer options: Settings > System > About, select `Android TV OS build` seven times.
   Then in Settings > System > Developer options turn on USB debugging.
2. On a computer on the same network, with `adb` (Android SDK platform tools):

   ```sh
   adb connect <tv-ip>
   adb install -r app-debug.apk
   ```

   Allow the debugging prompt on the TV the first time. iTv then shows among the apps.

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
on demand tabs `未配置资源站`. Start the app once, so that its folder exists, then push yours:

```sh
adb push sources.json /sdcard/Android/data/io.github.peterhayu.itv/files/sources.json
adb shell am force-stop io.github.peterhayu.itv
```

and open the app again. A missing or invalid file is ignored: the empty sample is used.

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
- 设置: Up / Down move, OK switches a row, Left / Right change 默认片头 and 默认片尾.

## Build locally

With JDK 17, the Android SDK (platform 34) and Gradle 8.9, run `gradle assembleDebug`; the APK
is `app/build/outputs/apk/debug/app-debug.apk`. Or open the folder in Android Studio.
