<div align="center">

# 🔞 WatchuuXXX

### The adult shelf of [Watchuu](https://github.com/khalsatorrent-droid/Watchuu). For grown-ups only.

[![CloudStream](https://img.shields.io/badge/CloudStream-repository-blueviolet)](https://github.com/recloudstream/cloudstream)

**34 extensions** · all marked NSFW

</div>

---

> ⚠️ **18+ only.** Everything here opens adult websites. If you are under 18, or adult content isn't legal where you live, please don't use this repository.

## 🤔 What is this?

[CloudStream](https://github.com/recloudstream/cloudstream) 📺 is a video app that starts out empty. **Extensions** are small add-ons that teach it how to use a website.

WatchuuXXX holds only the adult ones. Movies, TV, anime, music and live TV are in **[Watchuu](https://github.com/khalsatorrent-droid/Watchuu)**.

---

## 🚀 Add it to CloudStream

1. 📲 Open **CloudStream**, then **Settings → Extensions → Add repository**.
2. 🔗 Paste this link as the repository address:

   ```
   https://raw.githubusercontent.com/khalsatorrent-droid/watchuuxxx/main/repo.json
   ```

3. 👁️ If the list looks empty, turn on **NSFW** in CloudStream's settings for the types of extensions it shows.
4. 🧩 Open **WatchuuXXX** in the list and install the extensions you want.

---

## 🔁 Coming from Watchuu?

These extensions used to be in Watchuu. They get their updates from here now, so switch over once:

1. Remove the adult extensions you installed from Watchuu.
2. Add this repository with the link above.
3. Install them again from here.

---

## 🧺 What's on the shelf?

| Extension | Website |
|---|---|
| 8KPorner | 8kporner.com |
| Archivebate | archivebate.com |
| Beeg | beeg.porn |
| Blu Movies | xxxparodyhd.net |
| Camraja | camraja.com |
| Clips4Free | clips4free.is |
| Desihub | desihub.sh |
| Desihub1net | desihub1.net |
| Desihubskin | desihub.skin |
| Desimaal | desimaal.live |
| DropMMS | dropmms.com |
| FamilyPornHD | FamilyPornHD |
| FanXXX | fanxxx.org |
| Freeuseporn | freeuseporn.com |
| FullVideosPorn | fullvideosporn.com |
| Hot Movies | porn-xp.eu |
| Javct | javct.net |
| Kiss18 | kiss18.vip |
| LatestPornVideo | latestpornvideo.com |
| MMSHunt | mmshunt.net |
| Mmsvibex | mmsvibex.life |
| Moovlix | lumiaura.in |
| Porneec | porneec.com |
| Pornxday | pornxday.com |
| SupJav | supjav.com |
| Taboodaddy | taboodaddy.com |
| Tabooporn | tabooporn.to |
| TadkaX | TadkaX |
| UnusualPornX | unusualpornx.com |
| XFantazy | xfantazy.com |
| XVideoTube | x-video.tube |
| XoxoDrama | xoxodrama.com |
| xxx-tube | x-x-x.tube |
| Youperv | youperv.com |

🔒 **Sharing your device?** Set a PIN on your CloudStream profile, or keep this repository off shared devices.

---

## 🆘 Something's not working?

| Problem | Try this |
|---|---|
| 📭 The repository or an extension is empty | Turn on NSFW in CloudStream's settings. If it's only one extension, its website may be down or changed |
| 🛡️ It's stuck on a check | Open the extension's settings and look for a Cloudflare option |
| ▶️ A video won't play | Pick another source from the list |
| 🌐 Nothing loads at all | Your internet provider may block the site. Check your connection first |

Still broken? [Open an issue](https://github.com/khalsatorrent-droid/watchuuxxx/issues) 🐞 with the **extension's name** and **what you tapped**.

---

## 🤓 For developers

<details>
<summary><b>How it's built</b></summary>

The [`main`](../../tree/main) branch holds the source. The finished `.cs3` files and `plugins.json` are on the
[`builds`](../../tree/builds) branch. The [GitHub Actions](.github/workflows/build.yml) workflow builds and
publishes them when `main` changes, if Actions is enabled for the repository.

To build locally (JDK 17 + Android SDK):

```bash
./gradlew make makePluginsJson
```

`common/` is shared with [Watchuu](https://github.com/khalsatorrent-droid/Watchuu) and compiled into every
extension. A fix there needs to be copied to the other repository too.

</details>

<details>
<summary><b>Add a new extension</b></summary>

1. Copy an existing module folder and rename it.
2. Edit its `build.gradle.kts` (version, description, iconUrl) and keep `tvTypes = listOf("NSFW")`.
3. Write a `Plugin` and a `MainAPI` class.
4. Push. `settings.gradle.kts` picks up any folder with a `build.gradle.kts`.

</details>

---

## ⚖️ The serious bit

- 📦 **No videos are stored here.** This repository only holds code. What you see comes from other websites.
- 🚫 **Those websites aren't ours.** We don't run or endorse them, and we can't promise they're legal, safe or working.
- 🙋 **You're responsible for how you use it.** Follow the law where you live, and only watch what you have the right to.
- 🛠️ **No warranty.** It's provided as it is.
- ©️ **Own something shown on one of those websites, or appear in it?** Please contact that website, because we can't remove content from it.

<div align="center">

Made by [khalsatorrent-droid](https://github.com/khalsatorrent-droid)

</div>
