# Publishing AyPhone on Google Play

Everything to paste into Play Console, in the order Play Console asks for it.

| | |
|---|---|
| Package name | `com.ayphone.app` (the GitHub version stays `com.droidlink.app`; `com.droidlink.app` is taken on Play) |
| App bundle | `dist/AyPhone-<version>-play.aab`, built with `bash android/scripts/make-play-bundle.sh` |
| Icon | `store/play/icon-512.png` |
| Feature graphic | `store/play/feature-graphic-1024x500.png` |
| Screenshots | `store/play/screenshots/` (phone, at least 2) |
| Privacy policy | https://shubhangar.com/apps/ayphone/privacy/ |

The Play version has no built-in updater, no "install apps" permission and no READ_LOGS (Play updates it, and Play doesn't allow the rest). Otherwise it's the same app.

---

## 1. Create the app

**Home → Create app**

- App name: `AyPhone`
- Default language: English (United Kingdom), or your choice
- App or game: **App**
- Free or paid: **Free**
- Tick the two declarations (Developer Program Policies, US export laws).

## 2. App signing and the first upload

**Test and release → Testing → Closed testing → Create track** (call it "Friends"), then **Create new release**.

- Play asks about app signing: choose **Let Google manage and protect your app signing key** (the default). The bundle is signed with AyPhone's key, which becomes your *upload key*. Keep `android/keystore/` and `android/keystore.properties` backed up: every later upload must be signed with it. (If you ever lose it, Play can reset the upload key; the app itself keeps working.)
- Upload `dist/AyPhone-0.1.21-play.aab`.
- Release name: `0.1.21`
- Release notes:

  ```
  <en-GB>
  First release on Google Play.
  </en-GB>
  ```

## 3. Testers: 12 people, 14 days

New personal developer accounts must run a closed test with **at least 12 testers, opted in, for 14 days in a row** before Play lets you apply for production.

- **Testers tab → Create email list**: add 12 or more Google account emails (friends with Android phones). Add more than 12 in case some don't join.
- **Countries/regions**: pick the countries your testers are in (or all).
- Save, then send everyone the **opt-in link** shown on the Testers tab. Each tester must open it while signed in to that Google account, tap **Become a tester**, then install AyPhone from the Play Store link.
- Testers should keep it installed and open it now and then. Pausing the track restarts the 14 days; a tester leaving doesn't.
- Ask testers who already have the GitHub version to remove it: the two are separate apps. (Both apps show a "Two AyPhone apps are installed" card with a button to remove the other.)

## 4. App content (Policy → App content)

### Privacy policy
`https://shubhangar.com/apps/ayphone/privacy/`

### App access
Choose **All or some functionality is restricted**, then add instructions:

- Name: `Pairing with a Mac`
- Instructions:

  ```
  AyPhone is a companion app that connects an Android phone to the user's own Mac. There is no account or login. To use it: install the free AyPhone app for Mac from https://shubhangar.com/apps/ayphone/ (macOS 14 or later), open it, go to its Pairing page, then in AyPhone on the phone tap "Pair with Mac" and scan the QR code. Both devices must be on the same Wi-Fi (or paired over Bluetooth). Without a Mac, you can open the app and see its setup screens, but it can't connect.
  ```

### Ads
**No, my app does not contain ads.**

### Content rating
Start the questionnaire. Email: yours. Category: **All other app types** (utility/productivity).
- Violence, sexuality, language, controlled substances, gambling: **No** to all.
- "Does the app allow users to interact or exchange content?": **Yes** (it shows and sends your own text messages). It isn't a social network and doesn't share location.
- "Does the app share the user's current physical location?": **No**.
- "Does the app allow users to purchase digital goods?": **No**.

### Target audience and content
- Target age group: **18 and over** (it's not designed for children).
- Appeal to children: **No**.

### News app
**No.**

### Data safety
AyPhone sends data only to the user's own Mac, end-to-end encrypted, never to the developer or anyone else. Under Play's definitions that is not "collected" or "shared".

- Does your app collect or share any of the required user data types? **No.**
- (If Play still asks:) Is all data encrypted in transit? **Yes.**
- Account creation: **My app doesn't create accounts / no login.**

> If a reviewer disagrees, the cautious alternative is to declare "Messages (SMS)", "Contacts", "Photos", "Files", "Calls" as **collected, not shared, processed for app functionality, encrypted in transit, not optional**. Start with "No"; change it only if Google asks.

### Government apps, financial features, health
**No** to each.

## 5. Sensitive permission declarations

Play Console shows these when it reads the bundle (**Policy → App content → Sensitive permissions**, or prompts during the release). Each wants a description and often a short screen recording; record the videos on your phone (Android's screen recorder in Quick Settings), upload them to YouTube as **Unlisted**, and paste the link.

### SMS and Call Log permissions
`READ_SMS`, `SEND_SMS`, `READ_CALL_LOG`

- Core functionality: **Connected device companion app** (exception: "Connected device companion apps that enable sending/receiving of SMS or calls", for example a smartwatch).
- Description:

  ```
  AyPhone is a companion app for the user's own Mac. It mirrors the phone's text messages to the Mac and sends the replies the user types there (READ_SMS, SEND_SMS), and shows incoming and recent calls on the Mac so the user can answer, decline, end or call back from it (READ_CALL_LOG). Data goes only to the Mac the user paired by scanning its QR code, over local Wi-Fi, USB or Bluetooth, end-to-end encrypted. There are no servers and nothing is sent to the developer.
  ```

- Video (about 30 s): open a conversation in AyPhone for Mac, type a reply, show it sent from the phone; then call the phone and show the call appearing on the Mac and answering it there.

### Accessibility API
Service: `ControlService` ("Control from Mac"), optional.

- Is your app an accessibility tool? **No.**
- Description:

  ```
  Optional "Control from Mac": while the user mirrors their phone's screen to their own Mac, the accessibility service lets them tap, swipe and type on the phone with the Mac's mouse and keyboard (dispatchGesture and text input). It does not read or collect screen content, and nothing leaves the user's devices. It's off by default; the app explains what it does on the Setup screen before the user turns it on in Android's settings, and AyPhone works without it.
  ```

- Video: Setup screen showing the "Optional: control from Mac" explanation → turning it on in Accessibility settings → mirroring the screen on the Mac and clicking an app icon on the mirror, which opens on the phone.

### Foreground services
- **connectedDevice** (`LinkService`): `Keeps the encrypted connection to the user's paired Mac open, so notifications, messages and calls reach the Mac while the phone is locked. Shows an ongoing "Connected to <Mac>" notification.` Video: the ongoing notification while connected; a message arriving on the Mac with the phone locked.
- **mediaProjection** (`MirrorService`): `Mirrors the phone's screen to the user's Mac when the user starts screen mirroring and approves Android's screen-recording prompt. Stops when they stop mirroring.` Video: starting Mirror screen on the Mac, approving the prompt on the phone, the screen appearing on the Mac.

### Photo and video permissions
`READ_MEDIA_IMAGES`

- Core use: **Yes, frequent/broad access is core**.
- Description:

  ```
  The Mac app's Photos page shows the phone's recent photos as they're taken, so the user can drag any of them into apps on the Mac. That needs ongoing access to recent images, which the one-time photo picker can't provide. Photos go only to the user's paired Mac, end-to-end encrypted.
  ```

## 6. Store listing (Grow users → Store presence → Main store listing)

- App name: `AyPhone`
- Short description (80 characters max):

  ```
  Use your Android phone from your Mac: calls, texts, notifications and files.
  ```

- Full description:

  ```
  AyPhone connects your Android phone to your Mac, so you can stay on your laptop and still keep up with your phone.

  ON YOUR MAC
  • Calls: see who's calling, answer, decline or call back from the Mac.
  • Messages: read your texts and reply from the Mac's keyboard.
  • Notifications: your phone's notifications appear on the Mac, with reply and the app's own buttons.
  • Clipboard: copy on one, paste on the other.
  • Files and photos: send files both ways, and drag your latest photos straight into Mac apps.
  • Mirror screen: see and control your phone in a window on the Mac.

  A LITTLE EXTRA
  • Deck: your phone becomes big buttons for the app in front on your Mac, like Figma, Zoom or Spotify.
  • Scan to Mac: scan a document, text or photo with the phone's camera; it lands where you're working.
  • Pad: draw, sign a PDF or mark up your screen with your finger or S Pen.
  • Find my phone, lock the Mac, media controls and a home-screen widget.

  PRIVATE BY DESIGN
  No cloud and no account. AyPhone talks only to the Mac you pair, over your own Wi-Fi, a USB cable or Bluetooth, end-to-end encrypted. There are no servers, ads or tracking.

  YOU'LL NEED
  • The free AyPhone app for Mac (macOS 14 or later): shubhangar.com/apps/ayphone
  • An Android phone with Android 10 or later.
  ```

- App icon: `store/play/icon-512.png`
- Feature graphic: `store/play/feature-graphic-1024x500.png`
- Phone screenshots: `store/play/screenshots/*.png` (2–8; 1080×2340 is fine)
- **Store settings**: Category **Productivity**; contact email: yours; website: `https://shubhangar.com/apps/ayphone/`.

## 7. Apply for production (after the 14 days)

**Home → Apply for production**. Play asks a few questions about the test. Answer plainly:

- How did you recruit testers? `Friends and colleagues who use an Android phone with a Mac.`
- How easy was it to recruit testers? (pick honestly)
- Describe the engagement you received: e.g. `Testers paired AyPhone with their Macs and used notifications, messages, calls and file transfer daily.`
- What did you change based on feedback? (list real fixes made during the test)
- Who is the intended audience? `People who use an Android phone with a Mac.`
- How does your app provide value? `It brings calls, messages, notifications, clipboard and files from an Android phone to the Mac, without a cloud account.`
- Expected installs in the first year: your estimate.
- Is your app ready? **Yes.**

Google usually answers within about a week. Then create a **Production** release with the same bundle.

## 8. Later updates

1. Raise `versionCode` and `versionName` in `android/app/build.gradle.kts` (as for every release).
2. Add the version's entry to the "Fixes and improvements" list in `android/app/src/main/java/com/droidlink/app/ui/WhatsNew.kt`.
3. `bash android/scripts/make-play-bundle.sh` → upload `dist/AyPhone-<version>-play.aab` to a new release (closed testing first, then production).
4. Play updates people's phones by itself.

Keep the target API current: Google raises it every year (Android 16 / API 36 since 31 August 2026).
