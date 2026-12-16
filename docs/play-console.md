# Play Console sheet

What to enter when the app is created in the Google Play Console, in the order the console asks
for it. Background and decisions: spec sections 12.3 (G1 to G6), 12.5 (M7, "Beim Anlegen der App
in der Play Console"), 12.6 and 12.7, issues #33 and #137. The store texts themselves are in
[`fastlane/metadata/android/`](../fastlane/metadata/android/) (spec R5).

Every field is marked:

- **FIXED**: decided; the spec item is named.
- **PROPOSED**: a suggestion with its reason. It needs the owner's yes.
- **OWNER**: only the owner can supply it (account, money, identity, legal).
- **UNVERIFIED**: a rule or limit that could not be confirmed on a Google page. Check it in the
  console.

Rules and limits were checked on Google's help pages on **16 December 2026**; the pages are
listed under [Sources](#sources). Google changes these pages often, and the console's wording may
differ from the help pages. This is no legal or tax advice.

## 0. Before you start

These must be true before the app can be submitted for review. Several are not true today.

| Item | State | Mark |
|---|---|---|
| Developer account exists, identity verified | The identity check is presumably complete (owner, December 2026). G1: confirm it in the console. | OWNER |
| Account type and creation date | **Personal** (owner). The creation date decides whether the closed test of G1 applies (personal accounts created after 13 Nov 2023). | OWNER |
| EEA/UK trader declaration | Declared as **non-trader** for the personal account (owner, December 2026). Whether that fits a paid app is the owner's decision; see [0.1 Trader or non-trader](#01-trader-or-non-trader). | OWNER |
| Payments profile, bank account, tax information | Presumably set up (owner, December 2026). Needed for a paid app before the price can be set (M7). Tax forms (for example for sales in the US) are asked for in the payments profile; which ones is UNVERIFIED. | OWNER |
| Public address | With a paid app Google shows the full address of a personal account (M7, 12.6 "Zu klären vor der Veröffentlichung"). | OWNER |
| Impressum on the project site | Open question of spec 12.6; a draft with placeholders is in [`site-drafts/`](site-drafts/README.md). Decide before the first Play release, because the app earns money from version 1. | OWNER |
| Privacy policy names who is responsible | `site/privacy.html` and `site/de/datenschutz.html` name only the GitHub user and the issues as contact; name and address of the controller are missing (W2). | OWNER |
| Privacy policy is public | The URL below must load without login. Today the repository is private and publishing the site is switched off (W6, variable `PAGES_ENABLED`). | OWNER |
| Privacy policy linked inside the app | Google's User Data policy asks for "a privacy policy link or text within the app itself", also for apps that access no personal data. **The app has no such link today.** It needs a small change (for example a line in the settings that opens the policy URL in the browser); that is a code change and is not part of this sheet. | Follow-up |
| Refund contact route | M7 and the site say refunds are asked for "through the developer contact in the Google Play listing". That is the public e-mail address below. Whether it should be an address used only for the project is open (M7, issue #137). | OWNER |
| An App Bundle of the `play` variant, signed with the upload key | No workflow builds one yet (R4, R6). The first upload needs one, built by hand or by a first version of the R6 workflow. | OWNER |
| Store graphics | None exist yet (see section 4). | Follow-up |

### 0.1 Trader or non-trader

**OWNER decision.** The account is a personal account and is declared as non-trader today. The
app will be sold for €5 (M7). What Google says, checked on 16 December 2026 (sources:
[trader status declaration](https://support.google.com/googleplay/android-developer/answer/17594752),
[required account information](https://support.google.com/googleplay/android-developer/answer/13628312)).
This is no legal advice; Google itself says the same about its page.

- **Definition.** A trader is "any natural or legal person acting for purposes relating to their
  trade, business, craft or profession". Activity outside that, such as a hobby, is "unlikely" to
  make you a trader.
- **Criteria Google lists.** Among others a "profit-seeking motive": receiving remuneration "for
  your apps (for example, paid apps, in-app purchases, ad-sponsored apps) on a regular or
  commercial basis"; further the number of transactions, a business set-up and legal status (for
  example a D-U-N-S number). A paid app is named as an example of remuneration; Google does not say
  that every paid app makes its developer a trader. Whether one paid app at €5 by a private person
  is "regular or commercial" is left open by Google: **UNVERIFIED**.
- **Who decides.** "Google cannot evaluate your business activities or provide legal
  determinations of your trader status"; Google recommends "consulting with a legal professional"
  and says "You are solely legally responsible for ensuring that your declaration remains
  accurate."
- **Risk of a wrong declaration.** It is "strictly prohibited to falsely claim or create the
  impression that you are not acting as a trader"; misrepresentation "may result in account
  suspension or termination globally" or "global removal".
- **Changing later.** "you can update your declaration at any time in Play Console": account level
  under Manage account → Account details → About you; for traders each app is then confirmed under
  Policy and programs → App content.

| | Non-trader (today) | Trader |
|---|---|---|
| What buyers in the EEA and UK see | Google informs them "that consumer rights stemming from consumer protection laws do not apply" to the contract with the developer. For a paid baby monitor this notice may cost trust; how it looks in the listing is UNVERIFIED. | No such notice. From 1 Mar 2027 the developer (trader) name replaces Google in "Offered by" in the EEA and UK, with a self-certification of compliance with local laws. |
| Contact details shown | Legal name, country and developer e-mail (all personal accounts). Because the app is paid ("If you monetize on Google Play, Google displays your full address"), **the full address is shown in either case**. | The same, plus, for individual accounts, "a phone number and address"; a contact phone number must be provided. From 1 Mar 2027 a D-U-N-S number (if any) and a link to terms of service (if given) appear in "App support". |
| Consumer law duties (withdrawal right, warranty for digital content) | Google tells buyers they do not apply; whether that holds for a paid app is a legal question (UNVERIFIED). | Presumably apply to the developer as seller; Google's page does not spell this out (UNVERIFIED). |
| The refund promise of M7 | Stays as a voluntary promise. | Stays; it comes on top of the legal rights. |

**What the German Impressum question means in each case** (spec 12.6, "Zu klären vor der
Veröffentlichung"; no legal advice): the spec ties the question to the app earning money from
version 1 and to a partner link on the site (W1c), not to the Play declaration. Both choices
above therefore leave it open, and it must be settled before the first Play release. If an
Impressum is needed, it carries a postal address for service and is published on the project site
(W2); the draft with placeholders and the steps to publish it are in
[`site-drafts/`](site-drafts/README.md). Personal data goes in only when it is published, never
into the repository beforehand. Note that Google already shows the full address of a personal
account that sells an app, whichever status is declared.

## 1. Create app

Play Console → Home → Create app.

| Field | Value | Mark |
|---|---|---|
| App name | `NapReceiver: RTSP Baby Monitor` (30 characters). The limit is 30 characters. The example in the spec before this change, "NapReceiver: Baby Monitor for RTSP Cameras", has 42 and does not fit. Alternatives: `NapReceiver Baby Monitor` (24), `NapReceiver: Baby Cam Monitor` (29). German listing: `NapReceiver: RTSP-Babyphone` (27); alternatives `NapReceiver Babyphone` (21), `NapReceiver: Kamera-Babyphone` (29). Reason for the first choice: "RTSP" is what owners of such cameras search for, "baby monitor" / "Babyphone" is what parents search for; no price, ranking or emoji in the name (Metadata policy). The name can be changed later in the store listing. | PROPOSED |
| Default language | English (United States), `en-US`. German (`de-DE`) is added as a translation in the store listing. Reason: README, docs and the English site are the default; both texts exist. | PROPOSED |
| App or game | App | FIXED (spec 1) |
| Free or paid | **Paid.** Google: "Once your app has been offered for free, the app can't be changed to paid"; a paid app can later become free. Choose Paid here and set the price (section 7) before the first release in any track. Whether a free release on a test track already fixes the app as free is UNVERIFIED, so do not upload to any track before the price is set. | FIXED (M7) |
| Declarations | Tick the confirmations the dialog shows (at the time of writing: the Developer Program Policies and US export laws; the exact list is UNVERIFIED). Read them; they bind the account. | OWNER |

## 2. Package name and app signing (first upload)

| Item | Value | Mark |
|---|---|---|
| Package name | `io.github.sanieldous.napreceiver`. It is taken from the first uploaded bundle and can never be changed afterwards. Upload only a `play` release bundle; debug builds end in `.debug` and must never be uploaded. | FIXED (12.6) |
| App signing key | Let Google generate and keep it (the default for new apps). | PROPOSED |
| Upload key | Open question of R6, for the owner. **Option A:** the release key of [releasing.md](releasing.md) becomes the upload key. It already exists, is backed up and lives only in the GitHub environment `release`; the R6 workflow would need no new secret. It signs only the `foss` gate build today, which is never published. **Option B:** a separate upload key, created like the release key in releasing.md step 1, with its own secrets. A leak of one key then does not touch the other. Either way an upload key that is lost or leaked can be reset through the Play Console (Play app signing → "Request upload key reset"); the app signing key stays with Google. Google recommends that upload key and app signing key differ, which both options meet. Proposal: **A**, because it adds no second secret to look after and the key's only published role would be the upload. | PROPOSED / OWNER |

## 3. App content (Policy and programs → App content)

### Privacy policy

| Field | Value | Mark |
|---|---|---|
| Privacy policy URL | `https://sanieldous.github.io/NapReceiver/privacy.html` (German version `https://sanieldous.github.io/NapReceiver/de/datenschutz.html`, linked from the English page). The page must be public, over HTTPS and a normal web page. | FIXED (12.6 site address, W2) |

### App access (sign-in details)

There is no login, no account and no paid part inside the app. But every main function needs an
RTSP camera with sound in the same local network, which a reviewer does not have.

| Field | Value | Mark |
|---|---|---|
| Access | Declare that parts of the app need special access, and add one entry with no user name and no password and the instructions below. If the form insists on credentials, choose "all functionality is available without special access" and put the text into the field for other instructions. How Google's form handles an app that needs hardware is UNVERIFIED. | PROPOSED |
| Instructions | See the text below. | PROPOSED |
| Demo or public test stream | None. A public stream would depend on a third-party server, and a stream run by the owner would have to be reachable from the internet, which the app's own advice warns against. The foreground service video (below) shows real monitoring with a camera. Risk: a reviewer may still report the app as not working; then a test stream can be added later. | PROPOSED |

Proposed instructions:

> NapReceiver is a receiver for a camera the user owns. It plays the live RTSP stream of an IP
> camera in the same Wi-Fi network (for example a TP-Link Tapo C110) and needs no login. Without
> such a camera the reviewer can: confirm the safety note, go through the guided set-up, see the
> camera search (it finds no camera), enter an address by hand (for example
> rtsp://192.0.2.10:554/stream1) and see the connection test explain that the camera does not
> answer, open the settings, and start a test alarm (Settings → Alarm → Start test alarm). Monitoring
> itself needs a camera; the foreground service video shows it with one.

### Ads

| Field | Value | Mark |
|---|---|---|
| Does the app contain ads? | **No.** No ads and no ad SDK. | FIXED (M4, O3) |

### Content rating

| Field | Value | Mark |
|---|---|---|
| Contact e-mail for IARC | An e-mail address of the owner; the rating bodies write to it. | OWNER |
| Category | The category for apps that are not games, social or reference apps (named "All other app types" or similar; UNVERIFIED wording). | PROPOSED |
| Violence, sexuality, language, controlled substances, gambling, horror | No to every question. The app shows only the user's own camera. | PROPOSED |
| Users interact or exchange content | No. There is no chat, no sharing between users and no account. | PROPOSED |
| Shares the user's location | No. | PROPOSED |
| Digital purchases inside the app | No. The app is paid before download; there are no purchases inside it (M4). | PROPOSED |
| Unrestricted internet or web content | No. There is no browser and no web content. | PROPOSED |

The exact questions were not checked (UNVERIFIED). Answer every question about the app's own
content truthfully: it displays only what the user's camera shows.

### Target audience and content

| Field | Value | Mark |
|---|---|---|
| Target age groups | **18 and over** only. The app is for parents and carers, not for children. | PROPOSED |
| Consequence | Families policy requirements apply only when children are in the target audience. With 18+ only they do not apply. | PROPOSED |
| Appeal to children | Answer that the app is not designed to appeal to children. Google may reject an app whose listing "suggests otherwise" (for example young characters in the graphics). The app icon shows a sleeping baby face; keep screenshots and the feature graphic plain and adult (dark UI, the alarm, the settings), no cartoon children. | PROPOSED |
| Restrict minor access | Leave off. It blocks users Google thinks are minors; nothing in the app needs that protection. Switch it on if the owner prefers. | PROPOSED |

### News apps

| Field | Value | Mark |
|---|---|---|
| Is it a news app? | No. | FIXED |

### Data safety

Google: "'Collect' means transmitting data from your app off a user's device." Apps that collect
nothing must still fill in the form and can state that no data is collected or shared.

| Question | Answer and reason | Mark |
|---|---|---|
| Does the app collect or share any of the required user data types? | **No.** The app sends nothing to the developer or to any third party (N4, G6, O3). What it sends goes only to the user's own camera or router in the user's own network: | PROPOSED |
| | the stream request with the camera's user name and password (to the camera address the user entered or picked; the password goes as a digest when the app asks a camera for its streams; the RTSP stream itself is unencrypted, spec O13); | |
| | the camera search (ONVIF question and a look at RTSP ports 554 and 8554, only when the user taps it, no credentials); | |
| | during an outage, a TCP knock at the camera's RTSP port about once a second and a TCP connection to the router's DNS port, both closed at once without sending data (spec F16, PR #147); the result goes only into the on-device log; | |
| | with the VPN setting on (N4a), these connections may travel through the user's own VPN app to the user's own network. | |
| | The closest case Google describes is data the user uploads "directly to their own external drive or cloud storage account" that the app never collects or accesses; it needs no declaration. A camera the user owns is treated the same way here. This reading of the form is PROPOSED, not confirmed by Google. If the owner reads it differently, the honest alternative is: "User IDs"/"Other" for camera user name and password, collected, not shared, processed only to connect to the user's camera, not encrypted in transit (RTSP), not optional. | |
| Diagnostic log | Kept in memory on the phone. It leaves the phone only when the user shares or saves it (Android share sheet or file picker); the app itself sends it nowhere (N4). Sharing "based on a specific user-initiated action, where the user reasonably expects the data to be shared" does not count as sharing. If a user sends the log to the developer, for example in an issue, the user sends it, not the app. | PROPOSED |
| Settings file | Saved only where the user picks; holds no passwords. Not collected. | PROPOSED |
| Purchase and refund | Handled by Google Play outside the app; the app has no payment code (M7, G6). Payment data that Google Play itself collects does not go into the form (research of issue #137, not re-checked: UNVERIFIED). | PROPOSED |
| Security practices (encryption in transit, deletion request) | Asked only when data is collected or shared. With "No" above they should not appear. If they do: data is not encrypted in transit (RTSP), and there is no account and nothing on a server to delete. | PROPOSED |
| Independent security review | No. | PROPOSED |

On the phone, credentials are stored encrypted (AES-GCM, key in the Android Keystore, F4); Android
backup is off (`allowBackup="false"`). The form asks only about data that leaves the phone, so
this is background for the privacy policy, not an answer.

### Advertising ID

| Field | Value | Mark |
|---|---|---|
| Does the app use the advertising ID? | No. No library that reads it (O3). If the question appears (it is not described on the pages checked: UNVERIFIED), answer No. Check the merged manifest of the first bundle (App bundle explorer) for an `AD_ID` permission; there should be none. | PROPOSED |

### Government apps

| Field | Value | Mark |
|---|---|---|
| Developed by or for a government? | No. | FIXED |

### Financial features

| Field | Value | Mark |
|---|---|---|
| Financial features | "My app doesn't provide any financial features" (or the console's equivalent). Every published app must complete this form. | FIXED |

### Health apps

| Field | Value | Mark |
|---|---|---|
| Health features | **"My app doesn't provide any health features."** Every app must complete the form, also apps without health features. NapReceiver relays the sound and picture of a camera and watches the connection; it measures nothing about the child, analyses nothing and tells the user it is not a medical device and does not replace supervision (O13). It is not regulated as a medical device, so the "Medical device apps" option does not apply. | PROPOSED |

### Foreground service

The service `MonitorService` has the type `mediaPlayback`; it is the only foreground service type
in the manifest (`app/src/main/AndroidManifest.xml`). Apps targeting Android 14 or newer declare
every type they use, with a description, the impact if it is deferred or interrupted, and a video
link (G2).

| Field | Value | Mark |
|---|---|---|
| Type | Media playback (`FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK`). | FIXED (spec 4.4, G2) |
| Use case | Pick the case for continuing audio (and video) playback in the background, including streaming. If the list has no fitting entry, enter: "Background audio playback of the user's own live camera stream (baby monitor)". | PROPOSED |
| Description | "NapReceiver is a baby monitor receiver. When the user taps Start monitoring, a MediaSessionService of type mediaPlayback plays the live stream of the user's own RTSP camera in the local network: picture and sound while the app is open, sound only while the app is closed or the screen is locked, so that the parent keeps hearing the child's room. The service also watches the connection and sounds an alarm if it is lost. A media notification shows the state and the sound level, with mute and stop. The service runs until the user stops monitoring." | PROPOSED |
| Impact if deferred | "The parent would not hear the child's room after tapping Start, and a lost connection would not be noticed." | PROPOSED |
| Impact if interrupted | "The sound from the child's room stops without the parent noticing, and a lost connection to the camera raises no alarm. Preventing exactly this silent failure is the purpose of the app." | PROPOSED |
| Video link | An unlisted video (YouTube or similar; Google asks only for "a link to a video"). | OWNER |

What the video must show (Google: "the steps the user needs to take in your app in order to
trigger the feature"):

1. The app's home screen with a saved camera, monitoring off.
2. The user taps **Start monitoring**; picture and sound appear.
3. The user leaves the app (Home) and locks the screen: the media notification shows the state and
   the sound level, and the sound keeps playing (make a sound near the camera so that the level
   moves and it can be heard).
4. Mute and stop from the notification; the user taps stop and confirms, the notification goes.

Privacy for the video: point the camera at a neutral scene with no people and nothing of the home
that identifies it; do not show the camera page with its address, user name or password (O5).
The test camera of the end-to-end tests (`e2e/`) is an alternative to a real camera if it can be
shown on a phone.

### Full-screen intent

`USE_FULL_SCREEN_INTENT` is in the manifest for the alarm screen (F24, G3). From 22 Jan 2025 Google
grants it by default only to apps whose "core functionality is a high-priority use case of
setting an alarm or receiving phone or video calls" (example: "an alarm clock app"). Other apps
may use it after the user grants it, must ask on new installs and must degrade gracefully.

| Field | Value | Mark |
|---|---|---|
| Is full-screen intent core functionality (alarm or calling)? | **No.** NapReceiver's alarm reports a lost connection; it is not an alarm clock and not a calling app. Declaring it as an alarm app risks a rejection for a wrong declaration. The app already handles the permission missing: it checks `canUseFullScreenIntent()`, says so in the set-up step "Notifications" and in the checks before a start, links to the Android setting, and plays the alarm sound and vibration from the service with a high-priority notification (G3). Alternative for the owner: declare it as alarm functionality and explain the connection-loss alarm; Google decides. | PROPOSED |

### Other permissions

| Permission | Play Console | Mark |
|---|---|---|
| `SCHEDULE_EXACT_ALARM`, `USE_EXACT_ALARM` | Not used; nothing to declare. | FIXED (manifest) |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | Not used. The app opens Android's battery optimisation list instead (G4). Nothing to declare. | FIXED (G4) |
| `POST_NOTIFICATIONS` | Runtime permission, asked in the set-up; no Play declaration. | FIXED (N5) |
| `ACCESS_LOCAL_NETWORK` | Runtime permission on Android 17 (N5a, G5); no Play declaration was found (the permissions declaration page lists none for it: UNVERIFIED that none exists). | FIXED (N5a) |
| `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`, `WAKE_LOCK`, `VIBRATE`, `RECEIVE_BOOT_COMPLETED`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_MEDIA_PLAYBACK` | Normal permissions; no declaration apart from the foreground service above. The boot receiver only shows a reminder and starts no service (14.3). | FIXED (N5) |

Libraries may add permissions to the merged manifest. After the first upload, look at the
permissions of the bundle in the App bundle explorer and compare them with N5.

## 4. Main store listing (Grow users → Store presence → Main store listing)

| Field | Value | Mark |
|---|---|---|
| App name | From `fastlane/metadata/android/<locale>/title.txt` (limit 30). | PROPOSED |
| Short description | `short_description.txt` (limit 80): en-US 77, de-DE 79 characters. | PROPOSED |
| Full description | `full_description.txt` (limit 4000): en-US 2739, de-DE 2911 characters (line breaks counted). Order: a short opening on what parents get (picture and sound stay in the home Wi-Fi, no cloud), benefit bullets (private, sound with the screen off, alarm on a lost connection, one-time purchase), a footnote that the app never connects to the internet and that the camera's internet access is decided in the router (with a link to the guide), what you need (Android 13, a camera with a local RTSP stream with sound, the tested camera of `cameras.md`), the safety note of O13, then price and refund rule (M7). It names neither F-Droid nor a free variant (12.3: no free version is advertised anywhere). | PROPOSED |
| Wording rules | Google's Metadata policy: no emoji, no ALL CAPS (except a brand), nothing in the name or icon about store ranking or price, no "misleading, improperly formatted, non-descriptive, irrelevant, excessive, or inappropriate metadata", no unattributed testimonials ([source](https://support.google.com/googleplay/android-developer/answer/9898842)); repetitive or irrelevant keywords can lead to suspension ([source](https://support.google.com/googleplay/android-developer/answer/9859152)). Project rules on top: no superlatives, no claim that cannot be shown, no comparison with named products, and "safe"/"sicher" only about data (passwords, pictures staying at home), never as a promise about the child. | FIXED (O13) / PROPOSED |
| App icon | 512 × 512 px, 32-bit PNG **with alpha**, at most 1024 KB. `site/icon-512.png` has the right size but is a 24-bit PNG without alpha; export it again from [`design/app-icon.svg`](design/app-icon.svg) as RGBA. Google applies the round mask itself; the icon is full-bleed. | Follow-up |
| Feature graphic | 1024 × 500 px, JPEG or 24-bit PNG without alpha. Does not exist. Proposal: the icon's indigo, the face with the amber arcs and the app name; no child, no photo. | Follow-up |
| Phone screenshots | 2 to 8, PNG or JPEG, up to 8 MB each, each side 320 to 3840 px, 9:16 or 16:9 (long side at most 2.3 × the short side). For recommendations Google wants at least 4 at 1080 px or more (1080 × 1920 portrait). None exist. Plan of issue #33: take them in the emulator against the test camera, so no real camera image is shown. | Follow-up |
| Tablet, foldable, Wear, TV screenshots | Not needed; the app is made for phones. | PROPOSED |
| Video | None. | PROPOSED |

Sources of graphics in the repository: [`design/app-icon.svg`](design/app-icon.svg),
[`design/notification-icon.svg`](design/notification-icon.svg), the launcher icon in
`app/src/main/res/drawable/ic_launcher_foreground.xml` and `ic_launcher_monochrome.xml`,
`site/icon.svg` and `site/icon-512.png`. The name, icon and store texts are not under the GPL (M1).

## 5. Store settings (Grow users → Store presence → Store settings)

| Field | Value | Mark |
|---|---|---|
| App or game, category | App, **Parenting**. Google describes it as "Pregnancy, infant care and monitoring, childcare", which is what the app is for and where parents look. Alternatives: Tools ("Tools for Android devices") or Video Players and Editors; both describe the technique, not the purpose. | PROPOSED |
| Tags | Up to five, chosen from Google's list in the console. Look for tags about baby monitoring, parenting, security cameras and video players; which tags the list offers is UNVERIFIED. | PROPOSED |
| E-mail address | Required and **shown publicly**. It is also the route for refund requests (M7). | OWNER |
| Phone number | Optional for a non-trader; required and shown for a trader (see [0.1](#01-trader-or-non-trader)). | OWNER |
| Website | `https://sanieldous.github.io/NapReceiver/` (12.6), once it is published. | PROPOSED |
| External marketing | Leave on (default). | PROPOSED |

## 6. Countries and regions

| Field | Value | Mark |
|---|---|---|
| Countries | The owner's choice. The app speaks English and German. In the EEA and UK the trader rules of [0.1](#01-trader-or-non-trader) apply. | OWNER |

## 7. Pricing (Monetize with Play → Products → App pricing)

| Field | Value | Mark |
|---|---|---|
| Price | **€5.00**, one-time, no trial, no in-app products, no subscription. Enter it before any release in any track. | FIXED (M7) |
| How | Set the price in EUR; Play derives the prices for other countries from it, and each can be adjusted. Price changes can take a few hours to show. Whether the price you enter for EU countries includes VAT is UNVERIFIED: check that buyers see €5.00. Google collects and pays VAT for buyers in the EU and UK (research of issue #137, not re-checked). | FIXED (M7) / UNVERIFIED |
| Tax | Income tax and whether a trade must be registered are the owner's matter (12.5 note). | OWNER |
| Refunds | Google refunds a paid app by itself within two hours of purchase (once per app). The developer's own promise (on request, up to one week after buying, M7) is done in Play Console → Order management → the order → Refund. Google's page names no time limit for developer refunds, and does not say whether a refunded paid app is removed from the buyer's device (the spec's research says it is: UNVERIFIED). | FIXED (M7) |

## 8. Testing tracks

| Track | Use | Mark |
|---|---|---|
| Internal testing | Up to 100 testers; testers install a paid app **for free**. May skip the standard review. Use it for the first upload and to check the bundle. It does not count for the closed test of G1. | PROPOSED |
| Closed testing (G1) | Personal accounts created after 13 Nov 2023: at least **12 testers opted in for 14 days in a row** before production access can be requested; testers who opt out before 14 days do not count. Testers of a paid app in closed and open tests **must buy it** (12 purchases of €5). Refund them only after production access is granted, in case a refund removes the app or ends their participation (UNVERIFIED). | FIXED (G1, M7) |
| Production access | After the closed test: apply from the Dashboard; Google asks about the closed test, the app and production readiness. Review usually takes seven days or less. | FIXED (G1) |
| Open testing | Not needed. | PROPOSED |

## 9. Pre-launch report

Runs on uploads to the testing tracks, on Google's test devices. Expect, without a camera: the
safety note, the set-up, a camera search that finds nothing in Google's network (the search sends
its ONVIF question and tries ports 554 and 8554 on up to 256 addresses of that network) and
nothing that can be monitored. Check it for crashes and accessibility warnings, not for
monitoring. How the robot handles the first screen ("Got it" must be tapped) is UNVERIFIED; the
report's settings allow switching it off if it is no use.

## 10. Submit

1. All of section 0 is true, in particular the public privacy policy with the link inside the app.
2. App content complete (section 3), store listing and settings complete (sections 4 and 5).
3. Price set (section 7) before the first upload to any track.
4. Upload to internal testing, then the closed test (section 8), then apply for production.
5. Then the workflows R6 to R8 can take over uploads and the listing (issue #33).

## Sources

All checked on 16 December 2026.

- Store listing limits (name 30, short 80, full 4000, contact e-mail required):
  <https://support.google.com/googleplay/android-developer/answer/9859152>
- Graphic assets (icon, feature graphic, screenshots):
  <https://support.google.com/googleplay/android-developer/answer/9866151>
- Metadata policy (no emoji, ranking or price in the name):
  <https://support.google.com/googleplay/android-developer/answer/9898842>
- Categories and tags: <https://support.google.com/googleplay/android-developer/answer/9859673>
- Free and paid: <https://support.google.com/googleplay/android-developer/answer/6334373>
- Closed test for new personal accounts:
  <https://support.google.com/googleplay/android-developer/answer/14151465>
- Testing tracks, paid apps in tests:
  <https://support.google.com/googleplay/android-developer/answer/9845334>
- Refunds: <https://support.google.com/googleplay/android-developer/answer/2741495>
- Play App Signing: <https://support.google.com/googleplay/android-developer/answer/9842756>
- App content, privacy policy, sign-in details, ads, content rating:
  <https://support.google.com/googleplay/android-developer/answer/9859455>
- Privacy policy inside the app (User Data policy):
  <https://support.google.com/googleplay/android-developer/answer/10144311>
- Content rating: <https://support.google.com/googleplay/android-developer/answer/188189>
- Target audience: <https://support.google.com/googleplay/android-developer/answer/9867159>
- Data safety: <https://support.google.com/googleplay/android-developer/answer/10787469>
- Health apps declaration: <https://support.google.com/googleplay/android-developer/answer/14738291>
- Financial features declaration:
  <https://support.google.com/googleplay/android-developer/answer/13849271>
- Foreground services and full-screen intent:
  <https://support.google.com/googleplay/android-developer/answer/13392821>
- Foreground service types: <https://developer.android.com/develop/background-work/services/fgs/service-types>
- Permissions declaration: <https://support.google.com/googleplay/android-developer/answer/9214102>
- Developer information shown publicly:
  <https://support.google.com/googleplay/android-developer/answer/13628312>
- EEA/UK trader status: <https://support.google.com/googleplay/android-developer/answer/17594752>
