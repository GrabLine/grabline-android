# Privacy policy: GrabLine for Android

Last reviewed: **26 December 2026**, against version 0.2.0.

GrabLine for Android has no accounts, ads or analytics, and no GrabLine
servers. Nothing is sent to the GrabLine authors. The phone never listens on a
port. This matches the Phone section of the
[desktop privacy policy](https://github.com/GrabLine/GrabLine/blob/main/PRIVACY.md#phone).

## What the phone contacts

| Who | When |
| --- | --- |
| The PCs you paired | Over your local network, using the addresses from the QR code. The phone remembers the last address that worked. |
| Download servers | Only for downloads you start on the phone: the file host, the video site, or torrent trackers, DHT and peers. Peers can see your network address. |
| File servers you add | SFTP, FTP, FTPS, WebDAV (HTTPS only) or S3: only the server your link or saved account names, on its port. S3 without a custom endpoint uses Amazon's S3 hosts. SFTP host keys are remembered on first use and a changed key stops the download. |
| Websites you open in the built-in browser | The sites themselves and whatever their pages load, as in any browser. Known ad servers are blocked by default. |
| Your search engine | Only when you search from the address box: DuckDuckGo unless you choose Google or Bing. Nothing is sent while you type. |
| yt-dlp update servers | Only for updates you approve in the app. |

The app uses the internet permission for nothing else. It has no crash
reporting, no ads SDK and no Google Play services. Opening a project or support
link contacts that site in your browser.

The built-in browser uses Android System WebView, the web engine already on your
phone. Its maker's Safe Browsing check of dangerous sites stays on, and GrabLine
turns its usage reports off.

## What the phone stores

- The addresses of each paired PC, its certificate pin and its name.
- The phone's device key, kept in Android Keystore and not exportable.
- Saved server accounts (host, port, user name). Passwords, private keys and S3
  secrets are encrypted with a key held in Android Keystore and are never logged.
- A cached job list, queue settings and the outbox of links waiting for a PC.
- Finished and partial downloads in the folder you chose, and torrent resume data.
- For the built-in browser: bookmarks, open tabs, visited pages (at most 1,000,
  for 90 days; you can turn this off), and the cookies and site data websites set.
- Crash logs, which stay on the phone until you choose to share one.

**Settings, Browser, Clear browsing data** deletes the visited pages, cookies (this
signs you out of every site), site data, cache and open tabs.

Removing a PC in the app deletes its addresses, pin, key, cached jobs and
outbox. Uninstalling the app removes its data but not the files you downloaded.

## Signing in to websites in GrabLine

If you sign in to a site in the built-in browser, a download you start from it can
use that sign-in, on this phone only:

- Each server gets only the cookies its own site set, also after a redirect.
- Videos are tried without the sign-in first. If the site asks for one, yt-dlp gets
  that page's cookies in a temporary file that is deleted straight afterwards.
- Cookies are never written to GrabLine's database or logs, and never sent to a PC.

Pages cannot reach into the app: they get no access to files, camera, microphone or
location.

## What the phone does not do

It never reads cookies, signed-in sessions or saved passwords from other apps
or browsers, and it never sends cookies, visited pages or browser headers to the PC.

## Questions

Ask through [GitHub issues](https://github.com/GrabLine/grabline-android/issues).
Use [SECURITY.md](SECURITY.md) for a private security report. Do not attach
pairing codes, keys or crash logs you have not checked.
