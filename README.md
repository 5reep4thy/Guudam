# Guudam

A private messenger for Android. Chats exist on the two phones and nowhere else.

There are no accounts, phone numbers or IDs. Two people start a chat by scanning a code, and the server of [5reep4thy.com](https://github.com/5reep4thy) passes sealed packets between them without keeping any.

## What it does

- Text, photos, replies, reactions, disappearing messages, deleting on both phones
- Safety numbers, and a flower for each chat that is drawn from its number, the same on both phones
- Any colour for the app and for each chat, light, dark or black, four backgrounds, four bubble shapes, three typefaces, and the size of the text
- Optional: a passphrase, connecting through Tor, packets that hide when you write, and read receipts

Chats are between two people. There are no groups, calls or other devices for the same person.

## How it protects chats

- **Encryption:** Signal's own library, `libsignal`. A chat starts with PQXDH, which combines X25519 with ML-KEM-1024, and each message goes through the Triple Ratchet, which keeps adding new ML-KEM keys. Breaking it takes breaking both the classical and the post-quantum part.
- **Who is who:** the code that is scanned holds a secret, which also protects the exchange of keys. A quantum computer cannot get in between unless it has the code. Comparing the safety number shows whether anybody did.
- **Separate keys for every chat:** two people you talk to cannot tell from the keys that it is the same you.
- **On the way:** all packets have 4096 bytes and are sealed once more, so that type, length and counters do not show. Their addresses come from a secret of the two phones and change every hour.
- **On the server:** no storage and no log. A message waits on the sender's phone until the other one confirms it.
- **On the phone:** the database is encrypted with SQLCipher. Its key is sealed by the phone's security chip, and by the passphrase if there is one. Backups, screenshots, keyboard learning and message text in notifications are off. Photos lose their location and other details before they are sent.

## What it cannot do

- **Both phones have to be online at the same moment** for a message to arrive. That is the price of storing nothing. "Stay reachable" in Settings keeps the connection open in the background, for some battery.
- The server, or someone who watches its network, can see which internet addresses connect, and may notice that two phones are active at the same time. All chats of one phone use one connection, so the server could tell that they belong together. Tor hides the address, and "Hide when you write" blurs the timing. Nothing makes this impossible.
- Logs of the system around the server, such as Tailscale's, are outside this app.
- The other person can keep what you send. "Delete on both phones" and disappearing messages ask their app to delete, and a changed app could refuse.
- A lost phone means lost chats: there is no copy. Start again with a new invite.
- This app has not been checked by an independent expert. Do not rely on it where someone's safety depends on it.

## Set up

1. Set a key on the server, and turn on the chat server on your account page there: see "Messenger" in its README.
2. On your phone, choose **I run the server** and enter the site's address and the key.
3. **New chat**, **Make an invite**, and let the other person scan it. They need no address or key, as the invite holds both.

## Build

Needs JDK 17 and the Android SDK (platform 35). Set `ANDROID_HOME`, or put `sdk.dir=<path to the SDK>` in `local.properties`. With the NDK or `brew install llvm`, the app is much smaller. Gradle fetches a JDK 21 for the tests, as Signal's library needs it.

```bash
./gradlew testDebugUnitTest assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`. Debug builds also accept a server without HTTPS, for trying things out.

The tests let phones talk over a stand-in for the relay, and over the real server if it is built in `../../5reep4thy.com`. They also use every screen, and leave pictures in `app/build/screens`.

## Licence

[AGPL-3.0](LICENSE), the same as Signal's library `libsignal`. Whoever gets this app must also be able to get its source under that licence.
