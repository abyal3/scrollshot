# Scrollshot

Android app (Android 11+, built for the Honor Magic V5) that offers a **scrolling screenshot** right after you take a normal one.

## How it works
1. Press power + volume down as usual.
2. A blue **⇣ Scrollshot** pill appears at the top for a few seconds. Tap it.
3. The app waits for the phone's screenshot thumbnail to go away, then scrolls the page and stitches every screen into one tall PNG (sticky headers/footers are kept once).
4. It stops at the end of the page, at the max-screens limit, or when you press any volume key.
5. The result opens in a preview with Share / Open / Delete, and is saved to `Pictures/Scrollshots`.

There is also a **Scrollshot Quick Settings tile** to start one without taking a screenshot first.

## Setup on the phone
- Install the APK from the latest release.
- Open Scrollshot and tap **Fix** on each row: Accessibility service, Photo access (choose *Allow all*), Background.
- If Android says the accessibility setting is restricted: App info → ⋮ → *Allow restricted settings*.
- On Honor: Settings → Battery → App launch → Scrollshot → *Manage manually* (all on).

## Updates
Every push to `main` builds a signed APK in GitHub Actions and publishes it as release `vN`.
In the app, paste a GitHub token (optional while the repo is public) and tap **Check for updates** → **Download & install**.

Note: the signing keystore (`app/scrollshot.jks`) is committed so every build has the same signature and in-app updates install over the old version.
