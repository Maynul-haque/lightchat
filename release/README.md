# release/

Everything in this directory is **local-only** and must never be committed:

- `lightchat-release.keystore` — the Play release signing key. The keystore file and its password live offline (password manager / private backup). If the keystore is lost, Play Store key-upgrade is the only recovery.
- `keystore-info.txt` — keystore password reminder, if you keep one. Never commit it.
- `*.apk`, `*.idsig` — signed build outputs.

A past incident: an earlier commit (v1.1.0 era) briefly committed a keystore password file. It was removed from history and the password was rotated. Never commit keystore material again.
