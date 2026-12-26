# Privacy policy

This policy covers the Tomu app: the web app at app.tomu.foo, the Android app, and the server api.tomu.foo that both use to sync their lists. The website tomu.foo has its [own privacy policy](https://tomu.foo/en/privacy).

Last updated: 25 December 2026

## In short

- You do not need an account. We ask for neither an email address nor a phone number.
- Your lists are end-to-end encrypted. We cannot read what is in them, nor the names of your labels or your display name.
- There are no ads, no analytics, no tracking and no cookies set by us.
- We do not sell data.

## Controller

**{{businessName}}**\
{{name}}\
{{address}}\
[{{email}}](mailto:{{email}})

## What is stored on your device

So that the app also works without internet, it stores on your device:

- your lists, entries, labels and folders,
- the keys to your lists and shared labels,
- changes that have not been sent yet,
- your display name, if you enter one,
- your settings (for example language, large view and wastebin) and a random ID the app uses to put simultaneous changes in order,
- in the web app, also the program files, so it can start offline.

Syncing does not send folders or settings off the device. This storage is strictly necessary for the app to work the way you want it to (Section 25(2) No. 2 TDDDG).

## What our server stores

Lists and shared labels sync through our server, even if you have not shared them yet. Your device encrypts the content first. The server holds:

- a random ID for each list or shared label,
- the encrypted changes, each with a random ID, a sequence number and the time it arrived,
- the time of creation and of the last activity, updated at most once a day.

The key is only in the part of the link after the “#” sign. The app does not send that part to the server. The server also does not store who created or uses a list. While your device is connected, however, it can see which IDs that connection syncs.

The legal basis is providing the app you want to use (Art. 6(1)(b) GDPR). Without this data, devices cannot sync with each other.

## IP addresses

Every connection transmits your IP address for technical reasons. Our server only keeps it in working memory to limit abuse: while the connection is open, and for at most about two hours after you create a list or shared label. It shortens IPv6 addresses for this. It writes IP addresses neither to the database nor to logs.

The legal basis is our legitimate interest in a secure and working service (Art. 6(1)(f) GDPR).

## When you share a list or label

The link is the permission: anyone who has it can read and change the content. With a shared label, the others also see your display name and every list with that label. A shared link cannot be withdrawn. If you send it through another service, such as a messenger, that service's privacy policy applies.

## Android app

The Android app uses the same server and the same encryption as the web app. Its data is kept in the app's storage on your device. It is excluded from the backup in your Google account. If you change devices, Android may transfer it directly from the old one to the new one.

If you download the app from Google Play, Google processes data under its own responsibility. [Google's privacy policy](https://policies.google.com/privacy?hl=en) applies.

## Service providers

- **Cloudflare** delivers the web app and forwards connections to our server. In doing so, Cloudflare processes technically necessary data such as your IP address and the address requested, also to protect against attacks. Cloudflare does not receive the keys to your lists. We have a data processing agreement with Cloudflare.
- **{{hostingName}}** ([{{hostingDomain}}](https://{{hostingDomain}}), {{hostingCompany}}, Germany) supplies the rented server in {{hostingLocation}}, Germany, that holds the database with the encrypted data, and stores the backups of the server.

## Transfers to third countries

Cloudflare, Inc. is based in the USA, so data may also be processed outside the EU. Cloudflare is certified under the EU-US Data Privacy Framework. Transfers are based on the European Commission's adequacy decision (Art. 45 GDPR) and additionally on standard contractual clauses (Art. 46(2)(c) GDPR).

## Security

Content is encrypted on your device with AES-256-GCM and also sent over encrypted connections (TLS). On your device itself, the app does not add encryption of its own to lists and keys, so protect it with a screen lock.

## Retention and deletion

- **On your device**, data stays until you delete it. To remove everything at once, uninstall the Android app or clear the site data of app.tomu.foo in your browser. Without the link you cannot get back to your lists afterwards.
- **If you delete a list of your own**, it disappears from every device that has it as soon as that device is online again. With the wastebin on, this only happens once its time runs out.
- **On the server**, the encrypted data stays for a while even after you delete a list or an entry, because the server cannot tell that it was deleted. It automatically deletes a list or shared label after 12 months without activity. Opening the app with that list also counts as activity.
- **Backups** of the whole server are made daily. We keep the last three; older ones are deleted automatically. Data deleted from the server therefore usually disappears from the backups after about three days as well.

If you want us to delete data from the server sooner, write to [{{email}}](mailto:{{email}}) and include the part of the link **before** the “#” sign. Never send us the part after it: that is the key.

## Your rights

You have the right to access, rectification, erasure, restriction of processing and data portability. To exercise your rights, write to [{{email}}](mailto:{{email}}). As there are no accounts, we can only match stored data using the ID from the link (Art. 11 GDPR).

**Where processing is based on our legitimate interest, you can object at any time on grounds relating to your particular situation (Art. 21 GDPR).**

You can also lodge a complaint with a data protection supervisory authority, for example the Saxon Data Protection and Transparency Commissioner.

## Changes

If the app or the processing changes, we update this policy. The current version is always on this page.
