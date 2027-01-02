# Escape keys

An escape key gets someone out of their own locks. One key starts every waiting settings change,
turns the settings change delay and "After I unlock" off, and unlocks Commitment Lock.
Blocks themselves stay on.

1. The user opens Tamper protection and taps "Locked out? Use an escape key". Curbox shows a
   request code like `ABCDE-12345` and a button to ask for a key. The dialog's steps say to fill in
   the form at https://curbox.app/getescapekey/ and that email requests get no answer. Its button
   copies the code and opens the form. Commitment Lock has the same dialog.
2. You make a key for that code and pick when it runs out:

   ```bash
   node tools/escape-key/escape-key.mjs make ABCDE-12345 --expires 2h --copy
   ```

   `--expires` takes `30m`, `12h`, `3d`, `2w`, or a date such as `2026-12-31T18:00` in your
   local time. The default is one day. `--copy` (or `-c`) also puts the key on your clipboard.
3. The user pastes the key into the same screen.

A key works only on the phone that showed the code, only once, and only until it runs out. Using
it gives the phone a new request code. While Commitment Lock is set up, the code is that
app's, and it checks the key itself before it unlocks.

## The private key

Keys are signed, since Curbox is open source and anything built into it is public. The private
key lives at `~/.config/curbox/escape-key.pem`, outside the repository. Back it up, and never commit
or share it: anyone with it can unlock any Curbox.

`PUBLIC_KEY` in `app/.../utils/EscapeKey.kt` and `antiuninstall/.../EscapeKey.kt` must match it.
Print it with:

```bash
node tools/escape-key/escape-key.mjs public
```

If the private key is lost or leaks, make a new one with `keygen` (after moving the old file away)
and put the new public key in both apps. Phones keep accepting the old key until they update.

## Format

The phone signs nothing; it only checks. The tool signs the text
`curbox-escape:1:<request>:<expiry>` with ECDSA P-256 and SHA-256, where `<request>` is the 10
character request code without the dash and `<expiry>` is minutes since 1970 in UTC. The key is the
expiry as 4 bytes, then the 64 byte signature (r then s), in Crockford base 32, split into groups of
five. Both apps and this tool share this format, so change all three together.
