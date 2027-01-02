# Architecture

How the library reads and verifies a passport chip, and how the code is laid
out.

The rest of the documentation:

| Document | Covers |
|---|---|
| [design-notes.md](design-notes.md) | The library's design decisions, and why each is the way it is |
| [data-groups.md](data-groups.md) | What is read from the chip, group by group |
| [sample-app.md](sample-app.md) | The sample app: its structure, result screen, MRZ scanning and accessibility |
| [testing.md](testing.md) | What the unit tests cover, and how to test on a phone with a real passport |
| [releasing.md](releasing.md) | Publishing the library to Maven Central and releasing the signed sample app |
| [CONTRIBUTING.md](../CONTRIBUTING.md) | Building, the checks, and the house rules |

## Overview

An ICAO 9303 ePassport has a contactless chip holding the holder's details,
face image and other data in numbered files called data groups (DG1, DG2,
...), plus a signed security object, EF.SOd, carrying a hash of each one. A
read has three jobs:

1. **Get access.** The chip will not talk without proof that the reader has
   seen the printed page. Both access protocols, BAC and PACE, derive their key
   from three fields of the machine readable zone (MRZ): document number, date
   of birth and expiry date.
2. **Read the files** over an encrypted, authenticated channel (secure
   messaging).
3. **Verify** what was read: that EF.SOd was signed by a document signer that
   chains to a country's CSCA certificate, that every data group read hashes to
   the value EF.SOd holds, and, where the chip supports it, that the chip itself
   is genuine rather than a copy.

Verification is reported, never assumed. A read returns a `Passport` with
everything it got and a `VerificationReport` saying what held, what failed,
and what could not be checked. Deciding whether that is *good enough* is the
application's call, not the library's.

## Modules

| Module | What it is |
|---|---|
| `:passport-reader` | Android library: chip protocols, data model, verification, and the NFC reliability layer. No DI, no UI, no analytics. |
| `:sample-app` | Compose app showing the library in use: camera MRZ scan or manual entry, the read, and a result screen. |

The library's main dependencies are JMRTD, SCUBA and cert-cvc for the chip
protocols, BouncyCastle for cryptography, OpenJPEG (through jp2-android) for
JPEG 2000 images, and JNBIS for WSQ fingerprints. All are `implementation` dependencies: none of their types appears on
the public API. See [NOTICE.md](../NOTICE.md) for licences.

## The library at a glance

```mermaid
flowchart TD
    App["Your app"] --> Manager["reader/NfcPassportReaderManager<br/>ReaderMode, wait, settle, retry<br/>publishes NfcReadState"]
    App -.->|already has a Tag| Reader
    Manager --> Reader["NfcPassportReader<br/>trust store, error mapping"]
    Reader --> ChipReader["utils/ChipReader<br/>connect, APDU size, Passport"]
    ChipReader --> PassportNFC["utils/PassportNFC<br/>one read of the chip"]
    PassportNFC --> JMRTD["JMRTD / SCUBA<br/>(protocol layer)"]
    PassportNFC --> Verification["verification/<br/>passive, active, PACE-CAM"]
    Verification --> Trust["trust/CscaTrustStore"]
    ChipReader --> Mapping["mapping/<br/>third-party types stop here"]
    Mapping --> Model["data/ and model/<br/>Passport, VerificationReport"]
```

| Package | Holds |
|---|---|
| (root) | `NfcPassportReader`: read a chip from a `Tag` you already have |
| `reader/` | `NfcPassportReaderManager` (the whole flow), `NfcReadState` and `ReadStage`, adaptive settle timing, per-instance tag hand-off |
| `timing/` | `NfcReadTimingConfig` and `NfcTimingPresets`: every delay in the library |
| `mrz/` | `MrzKey`, the checked MRZ fields a chip's access key comes from, and `MrzParser`, which finds one in recognised text |
| `data/` | `Passport` and the details it carries |
| `model/` | `VerificationReport`, `CheckResult`, `DataGroupHash`, `CertificateDetails`, `DocumentFeatures`, `FaceDetails`, the error types |
| `verification/` | Passive Authentication, Active Authentication, PACE-CAM's chip proof, and the signature and chain checks they share |
| `trust/` | `CscaTrustStore` and the loader for the bundled CSCA certificates |
| `crypto/` | The BouncyCastle provider every `getInstance` call is given |
| `mapping/` | Conversion from JMRTD, SCUBA and X.509 types into the library's own |
| `utils/` | The chip read itself, and the pure decisions around it (which chip-authentication keys are safe and which to try first, which terminal credentials, which PACE variants to try and when to retry) |

Public API lives in `data/`, `model/`, `mrz/`, `reader/`, `timing/` and `trust/`, plus
`NfcPassportReader`. Everything else is `internal`. The API is recorded in
`passport-reader/api/passport-reader.api`, and `apiCheck` (part of `check`
and `tools/checks.sh`) fails when it changes (see
[design-notes.md](design-notes.md#public-api)).

## A read, step by step

`NfcPassportReaderManager.readPassport()` runs the whole flow. Progress is
published as `NfcReadState` on a `StateFlow`; while the chip is being read,
`NfcReadState.Reading` carries a `ReadStage` reported as each stage starts,
never estimated.

**1. Wait for the passport.** The manager resets ReaderMode for a clean RF
field, enables it, and waits for a tag. The platform can silently drop a
ReaderMode registration when it re-applies NFC routing, so the registration is
re-asserted on a schedule (`readerModeReassertDelaysMs`) while waiting.

**2. Settle.** After detection the manager waits before the first command, so
the field stabilises. The delay adapts: it grows after a tag is lost early and
shrinks after a success (`NfcAdaptiveTiming`). If the passport slips off and
back during the settle, Android issues a new `Tag` and refuses I/O on the old
one, so the read uses the newest tag delivered while settling.

**3. Connect and probe** (`ReadStage.Connecting`). `ChipReader` connects
`IsoDep` with a long timeout, then reads EF.CardAccess, which needs no
authentication. Whether the chip answers with the file decides, together
with the phone's support, whether to use extended-length APDUs (4 KB blocks
rather than 223 bytes). After a stabilisation delay, EF.CardAccess is read
again for its PACEInfos.

**4. Authenticate** (`ReadStage.Authenticating`). With PACEInfos, PACE is
tried with each offered variant that can run (`PaceVariants`): PACE-CAM first,
then the integrated and the generic mapping, ECDH before DH, strongest cipher
first. A variant is retried only when its failure says a retry could help
(`PaceRetry`). Without them, BAC. For PACE-CAM, EF.CardSecurity is read at this
point, since it lives outside the passport application.

**5. Read the small files** (`ReadStage.ReadingData`). EF.SOd first: it is the
signed list of which data groups exist. Then DG1 (the MRZ), DG14
(chip-authentication keys) and EF.CVCA, which are asked for whether or not
EF.SOd lists them. Chip Authentication runs here when DG14 offers it,
replacing the session keys with ones only a genuine chip can derive. Terminal
Authentication would run here too, but needs an issuing state's inspection
credentials, and the public API has no way to supply them yet. DG15 (the
Active Authentication key) is read when EF.SOd lists it.

**6. Read the face** (`ReadStage.ReadingPhoto`). DG2 is most of the bytes and
most of the wait. Then the optional groups EF.SOd lists: DG5, DG7, DG11, DG12,
DG13 and DG16. One the chip refuses, or that does not parse, is logged and left
out, and the read goes on. DG3 would be read only after Terminal
Authentication had succeeded, so in practice it is not read; DG4 is never read.

**7. Verify** (`ReadStage.Verifying`). See [Verification](#verification).

**8. Build the result.** `ChipReader` decodes the images that verification
showed to be the issuer's (`utils/ImageGate`), and maps everything through
`mapping/` into a `Passport`. Images not decoded are listed in
`undecodedImages`, with the reason. The manager disables ReaderMode on
success. On failure it leaves ReaderMode on, so the user can retry without a
button press.

How long each stage takes is in
[design-notes.md](design-notes.md#where-the-time-goes).

## Verification

Chip and Terminal Authentication run during the read, in step 5. Everything
else runs after the files are read, in `PassportNFC.verifySecurity()`:
Passive Authentication, the EF.CardAccess check, PACE-CAM's chip proof and
Active Authentication. All of it lands in a `VerificationReport`. Each check
is a `CheckResult`: a `CheckVerdict` (`SUCCEEDED`, `FAILED`, `NOT_PRESENT`,
`NOT_CHECKED`, `UNKNOWN`) and a reason. A check is null when the read never
reached it. `pace` is also null when PACE was not used and no signed DG14
lists it.

| Report field | Check | Where |
|---|---|---|
| `basicAccessControl` / `pace` | Which access protocol ran and whether it completed. `pace` is then held to DG14's signed PACE list whichever protocol ran, and fails if EF.CardAccess hid PACE | `PassportNFC`, `utils/CardAccessCheck` |
| `documentSignature` | EF.SOd's signature verifies against the document signer certificate | `verification/PassiveAuthentication` |
| `certificateChain` | The document signer chains to a trusted CSCA | `verification/PassiveAuthentication` |
| `dataGroupHashes` | Every data group read hashes to EF.SOd's value | `verification/PassiveAuthentication` |
| `chipAuthentication` | Chip Authentication, or PACE-CAM's chip proof checked against EF.CardSecurity, each held to the key the issuer signed; `NOT_PRESENT` when the chip offers neither | `PassportNFC`, `verification/SignedKeyBinding`, `verification/ChipAuthenticationMapping` |
| `activeAuthentication` | Active Authentication: the chip signs a fresh challenge with the key in the signed DG15 | `verification/SignedKeyBinding`, `verification/ActiveAuthentication` |
| `terminalAuthentication` | Terminal Authentication (not reachable through the public API yet) | `PassportNFC` |

The report also carries `hashes`, one `DataGroupHash` per group EF.SOd lists,
and `chainCertificates`, the chain `certificateChain` checked: document signer
first and CSCA last, or the document signer alone when no chain to a trusted
CSCA could be built.

**Passive Authentication** is written from ICAO 9303-11 and parses EF.SOd with
BouncyCastle, not JMRTD. It hashes the bytes exactly as the chip sent them: a
parsed file re-encoded is not guaranteed to be byte-identical. JMRTD caches
every file it has read for the life of the session, so verification asks for
each group again at no extra cost over the air. The hash list may use SHA-224,
SHA-256, SHA-384 or SHA-512, the four ICAO 9303-12 permits, or SHA-1; any
other algorithm fails `dataGroupHashes`.

**A chip's proof counts only for the issuer's key.** Chip Authentication and
Active Authentication show that the chip holds the private key for the
public key it presented, which a clone can do with a key of its own. So each
is held to the key in a signed file: the DG14 or DG15 bytes Passive
Authentication hashed and matched, or for PACE-CAM a verified
EF.CardSecurity, with the signature and chain both holding.

| Signed data | Verdict |
|---|---|
| The key's file differs from what EF.SOd signs, or the signature fails | `FAILED` |
| Signature good, but no chain to a trusted CSCA | `NOT_CHECKED` |
| Signature and chain hold, and the key is in the signed file | the protocol's own outcome |

For Chip Authentication the table applies to a success; one that failed or
never ran keeps its own verdict.

When PACE-CAM was checked, its verdict decides: it is held to
EF.CardSecurity, so a PACE-CAM success stands even when DG14's check fails,
and its reason says so. When PACE-CAM could not be checked, DG14's verdict
stands.

Chip Authentication has to run during the read, before Passive
Authentication, so it keeps the DG14 bytes it used and
`verification/SignedKeyBinding` compares them byte for byte with the hashed
ones afterwards. Active Authentication runs after Passive Authentication and
sends no challenge unless the key is the issuer's. Neither relies on the
chip answering a second read of a file the same way as the first.

**EF.CardAccess is unsigned**, so a cloned chip could hide PACE in it and
force the weaker BAC. ICAO 9303-11 §4.2 requires holding it to the signed list
in DG14, which is why the check applies to BAC sessions too. That check uses
DG14 exactly as Passive Authentication hashed it, and only when EF.SOd's
signature and chain held.

**`dataGroupHashes` passing does not mean every listed group was compared.**
DG3 and DG4 are never requested without Terminal Authentication, and an
optional group the chip refuses is recorded without a computed hash rather
than failed. A `DataGroupHash` whose `compared` is false was not checked; the
sample app lists those as "Not checked".

**An EF.CardSecurity that gives no key after PACE-CAM is `FAILED` when EF.SOd
chains**, whether the chip refused it, it could not be read or parsed, or it
holds no elliptic-curve key. A chip that did PACE-CAM must hold a readable one
with its key in it, and withholding it is what a clone would do. When EF.SOd
does not chain either, it is `NOT_CHECKED`. A passport that moved cannot cause
this: a failed exchange ends the read. A chip whose PACE answer held no proof
to check is `NOT_CHECKED` either way.

### Trust anchors

`CscaTrustStore` holds the CSCA certificates passive authentication chains to.
The library bundles the German BSI master list, split into self-signed roots
(anchors) and link certificates (used for path building only), and loads it
in the background when `NfcPassportReader` is created. An app can add its own
certificates; see the README. If the bundle cannot be loaded, every read ends
with `TrustOrPassiveAuthFailed` before the chip is touched, whatever the app
added: reading on would report genuine passports as untrusted.
`tools/update-csca-masterlist.sh` refreshes the bundle. It checks the master list's CMS signature against the signer
certificate the list itself carries, which proves integrity but not origin:
the signer is not chained to a BSI root, so authenticity rests on the HTTPS
download and on checking the printed signer. Five countries have no
anchor in the BSI list; see [NOTICE.md](../NOTICE.md).

The chain is judged at the time the document was signed: EF.SOd's CMS
signing-time attribute when the signature verifies, otherwise the document
signer certificate's start date, and never later than now. A passport signed
while its document signer certificate was valid therefore still chains after
that certificate expires, which is the usual state of an expired passport. A
chain that fails at that time is tried again at now, so a signing time
outside the signer's validity (pre-dated, or a two-digit year read in the
wrong century) cannot fail a document that chains today. The reason in
`certificateChain` says which time decided it: "at signing time", "when the
document signer was issued" or "now". EF.CardSecurity is judged the same
way. Whether the document itself has expired is a separate question for the
app.

The cost is that the document signer certificate's expiry is not enforced.
The signing time is the signer's own claim, and a document without one is
judged at the certificate's start date, so its expiry never comes into it.
Either way, a document signer key compromised after its certificate expired
can still sign documents that chain. The passports tested so far carry no
signing time, so in practice the start date is the common case. PKIX does
not check a trust anchor's own validity dates, at any time. Revocation
is not checked either, as the trust store comes from a master list, with no
CRLs. SECURITY.md says the same.

## Errors

Every failure reaches the caller as a `PassportReadException` subtype:

| Type | Means |
|---|---|
| `WrongMrz` | The chip refused the MRZ-derived key, or an MRZ field was malformed |
| `AuthenticationFailed` | Access was refused for another reason, such as a blocked PACE password |
| `PaceFailed` | PACE could not be completed, or a variant failed in a way that stops further tries |
| `TagLost` | The passport left the field, at any point up to the end of verification |
| `NfcIo` | A transport or chip fault mid-read |
| `NoTagDetected` | No passport arrived before `awaitTagTimeoutMs` |
| `TrustOrPassiveAuthFailed` | The bundled CSCA certificates could not be loaded, so no read can start, or a cryptographic error (`GeneralSecurityException`) stopped one. Failed checks are not errors: they are verdicts in the report |
| `Unknown` | Anything else, with its cause |

An exchange that does not complete once secure messaging is in place always
ends the read, even part way through an optional file or during verification
(`utils/MonitoredCardService`; see
[design-notes.md](design-notes.md#nfc-and-timing)). So a returned `Passport`
is never one that moved half way.

`model/error/JmrtdErrorMapper` makes the classification. It decides on the
status word, which SCUBA copies up through every wrapper, and on JMRTD's
protocol step. The one use of message text is Android's "Tag ... is out of
date", which is the only thing that tells a superseded tag from another
`SecurityException`.

Each exception carries `titleRes` and `messageRes` (string resources the app
can override by name), `messageArgs`, and a plain-text `technicalDetails` for
bug reports. Error copy lives in string resources, not Kotlin, so an app can
reword or translate it without touching the library. Two things are deliberately plain
English strings instead: `technicalDetails`, and the `CheckResult` reasons in
the report, which are diagnostics apps may show but are not localised.

## Known limitations

- TD3 passports only; no TD1 or TD2 identity cards.
- Five countries (GH, IR, KZ, NG, YE) have no CSCA anchor in the bundled
  list.
- `dataGroupHashes` can pass with groups uncompared (DG3, DG4, refused
  optional groups); check each `DataGroupHash`.
- Never exercised on a real chip: Terminal Authentication, PACE-CAM, Active
  Authentication, ISO/IEC 39794 biometrics, and DG5, DG7, DG11, DG12, DG13 and
  DG16. Each is known from the specification, worked examples and tests.
- A PACE-CAM chip whose DG14 lists no PACEInfos is not checked against
  EF.CardSecurity, although ICAO 9303-11 §4.2 allows it.
- Terminal Authentication cannot be used through the public API: the trust
  store a read uses is built inside `NfcPassportReader`, and nothing lets an
  app add inspection-system credentials to it. When it is opened up, it will
  also need a way to sign remotely, since credentials are currently a
  `PrivateKey` in a `KeyStore`.
- "Could not find the chip" cannot distinguish a passport never seen from one
  seen and lost before the app was told.
