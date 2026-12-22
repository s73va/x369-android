# x369 Coins

This edition is bitchat with a self-custody coin wallet. Type `/wallet` in any
chat. It installs next to the business app as `com.s73va.x369.coins`.

Everything runs on test networks. No coin here is worth money.

| Coin | Network | How it talks to the network |
| --- | --- | --- |
| USDT | Stable testnet (chain 2201), USDT0 is the native coin | JSON-RPC, transactions signed on the phone |
| ZEC | Zcash testnet, shielded only | The phone scans blocks from a public server |
| XMR | Monero stagenet | The phone scans blocks from a public node |

All traffic follows the app's Tor switch, with one exception: the Zcash library
always downloads the public blocks directly. That shows the server that the
phone uses Zcash, but not its balance or payments.

One 24-word BIP-39 phrase holds every coin:

- USDT: `m/44'/60'/0'/0/0`
- ZEC: the standard ZIP 32 account 0
- XMR: `m/44'/128'/0'/0/0`, read little-endian and reduced modulo the ed25519
  group order, used as the secret spend key

The phrase is kept in Android's encrypted storage, left out of backups, and
removed by the emergency wipe.

## Licence

The source in this repository keeps its own licence, but an app built from it
carries the licences of two libraries:

- Monero, `im.molly:monero-wallet-sdk`: GPL-3.0
- Zcash, `com.zodl.android:zcash-android-sdk`: AGPL-3.0, and its authors say it
  may not be put on Google Play without a commercial licence from them

So a built app may only be shared with its full source available, and not
through Google Play.

## Keeping the Zcash library current

The library is pinned to a snapshot upload, because its releases since the NU8
network upgrade are not on Maven Central. The snapshot repository may delete
old uploads. If the build can no longer find it, move to a newer one, or to a
Maven Central release of 9.0.0 or later.

Gradle fails with "Multiple entries with same key" when it writes
`gradle/verification-metadata.xml` for this library. Temporarily remove the
three `com.zodl.android` components from the file and add
`<trust group="com.zodl.android"/>` to its trusted artifacts, run the update,
then undo both. For a new version, replace the checksums with `sha256sum` of the
downloaded `.aar` and `.module` files.
