# x369 Coins

This edition is bitchat with a self-custody coin wallet. Type `/wallet` in any
chat. It installs next to the business app as `com.s73va.x369.coins`.

Everything runs on test networks. No coin here is worth money.

| Coin | Network | How it talks to the network |
| --- | --- | --- |
| USDT | Stable testnet (chain 2201), USDT0 is the native coin | JSON-RPC, transactions signed on the phone |
| XMR | Monero stagenet | The phone scans blocks from a public node |

All traffic follows the app's Tor switch.

One 24-word BIP-39 phrase holds every coin:

- USDT: `m/44'/60'/0'/0/0`
- XMR: `m/44'/128'/0'/0/0`, read little-endian and reduced modulo the ed25519
  group order, used as the secret spend key

The phrase is kept in Android's encrypted storage, left out of backups, and
removed by the emergency wipe.

## Licence

The source in this repository keeps its own licence. The Monero library
(`im.molly:monero-wallet-sdk`) is GPL-3.0, so an app built with it can only be
distributed under GPL-3.0 terms, with its source available.
