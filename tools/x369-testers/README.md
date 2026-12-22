# AI testers for x369 Coins

Four Claude agents, each playing a different user (`personas.json`), use the app
on Android emulators and write bug reports with screenshots. The workflow is
`.github/workflows/x369-ai-testers.yml`. The screen reader, the typing script, the
encryption and the persona idea come from
[mobile-agent-testers](https://github.com/pierridotite/mobile-agent-testers) (MIT),
pinned to one commit.

What differs from that tool, and why:

- A second phone, Bob, is nearby, because a chat app needs somebody to talk to
  (`nearby.py`).
- USDT runs on a throwaway local chain, as in `x369-coins-e2e.yml`, so the
  testers get coins without a faucet.
- The phones' internet is closed except for the Zcash and Monero test networks.
  The agents read what the app shows, and public channels would let strangers
  write to them.
- An agent can run one command only, `./phone`, instead of all of `adb`.

## Running it

1. Add a repository secret named `CLAUDE_CODE_OAUTH_TOKEN`, made with
   `claude setup-token`. Delete it when the tests are over.
2. Set `mode` to `agents` and push. `smoke` checks the setup with no AI.

Each agent stops at 300 turns or $3 of usage. Results are encrypted for the
holder of the private half of `results_public.pem`. Findings can be wrong: check
each one before fixing it.
