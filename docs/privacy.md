# Privacy in Aquagenda

Aquagenda works with a local-only database by default. Portable exports contain Aquarium records,
not authentication tokens, billing information, or app secrets. When an account-enabled build is
configured, Aquagenda sends account-owned Aquarium records to that configured backend and keeps
secure authentication tokens in Android's encrypted keystore-backed storage.

Aquariums no longer have a photo. The app deletes the photos an earlier version kept on the device and neither
sends, downloads nor exports any. Photos that version had synchronised stay in the account's private storage until
the account is deleted or the backend is reset before production. An older export that contains photos still
imports, without them.

Sharing an Aquarium (#100) is optional and needs an account. Its participants, six at most, see each other's display
name, which each person types, and everything recorded in that Aquarium; never an e-mail address. The server stores who
takes part, since when, who recorded each row and who last did, skipped or moved each Tâche. The Chronologie and the
spreadsheet export of a shared Aquarium show those names, so an export made by one participant contains the others'
display names. An invitation link holds a random token, valid seven days: the server
keeps only its hash, the owner's phone keeps it encrypted, and it is placed after the `#` so the website never receives
it. It is never written to a log, an analytics event or a crash report. An invitation opened without an account is kept
encrypted until it is answered. QR codes are read by Google's own scanner: the app neither asks for the camera nor
receives the picture. Someone who leaves or is removed loses access at
once and the Aquarium is deleted from their phone; what they recorded stays in its history.
When an owner deletes their account, their shared Aquariums are not deleted: their rows move to an identifier that is
no account, the owner's name and membership are erased, and the Sessions they recorded stay without an author. The
Aquarium has no owner and no Pro until a Member recovers it and becomes its owner. It is deleted once its last Member
leaves or deletes their account. A Member who deletes their account leaves their entries in others' Aquariums,
without their name.
The other participants of a shared Aquarium are told on their phones, through Firebase Cloud Messaging, when someone
records a Session, completes a Tâche or adds or removes inhabitants; each participant can turn this off per Aquarium,
for Sessions, inhabitants, Tâches or one Tâche. The message holds only what the notification shows (see
privacy-observability.md). The server keeps each phone's push token with its account until the app signs out.

The app's Privacy action always presents this local summary. A hosted privacy URL is intentionally
not assumed by the repository and must be supplied explicitly through `AQUALOG_PRIVACY_URL` before publication.

The hosted terms of use are supplied the same way through `AQUALOG_TERMS_URL`. When they are configured,
More → Help shows a « Conditions d’utilisation » row, and the Offer (in onboarding and from More) links
to both the terms and the privacy policy. A page that is not configured has no row and no link. Both
settings must be `https://` URLs.

Support is an e-mail the user writes from their own e-mail app (see [support](support.md)): the app only
pre-fills the recipient and a subject with its name and version, and sends nothing itself.


## Purchase processing with RevenueCat

When purchases are configured, RevenueCat processes store transaction information and an opaque
account identifier to manage Pro access. Aquagenda does not set a customer email,
Aquarium name, water values, notes or advertising identifier in RevenueCat; automatic device identifier
collection and SDK diagnostics are disabled. Purchase data and SDK technical data remain a separate
processing purpose from the allowlisted product analytics channel. The hosted privacy policy must
identify RevenueCat and the applicable store before distribution.

Account deletion requests remove the RevenueCat customer before completing Supabase deletion, with
retry on failure. Deleting account data does not cancel an active Google Play subscription; that is
managed through Google Play. See [RevenueCat setup](revenuecat-setup.md) for the external validation protocol.

## Feedback and reviews

Users can send a feedback message to the developer, with or without an account. Signed-in feedback is
stored against the account. Anonymous feedback is stored with a random install identifier generated on
the device, which is used only for rate limiting. Each message also carries its kind, the app version,
the app language and, optionally, a species identifier. Anonymous messages are not linked to any
account and are not deleted by account deletion; the device clears its install identifier when the
account is deleted. Feedback sent with an account is deleted with that account. If a signed-in session
cannot be refreshed, the message is sent without an account and is then kept after account deletion.
The install identifier is backed up with the app's data by Android backup and is reset by clearing the
app's storage. Do not write personal information in a message.

Aquagenda asks for a Google Play review on the fifth calm new Session (no value out of range, not a
Cycling Aquarium), then at most every 30 days. The first time, a one-time dialog explains the request
and its « Laisser un avis » button opens the Google Play page of the app; later requests use Google's
own in-app window. The app never asks about the user's opinion first and does not learn whether a
review was written. Settings also offer a « Noter Aquagenda » entry.

## Operational notifications

LogSnag receives closed payment lifecycle categories from authenticated server webhooks, and review-flow request events, a first-install signal and closed usage events (onboarding completed, first and new Sessions, Tâches created or done, invitations shared or accepted, exports, paywall views with their closed source) from release builds outside Firebase Test Lab. Each also adds one to a global LogSnag Insights counter: trials started, paid annual subscriptions (direct or converted trials), lifetime purchases, review requests, installations and each usage event. The first-install signal is sent once per fresh install, never for an update or an Android backup restore, App events carry only the release channel. Sandbox payments send nothing. No account ID, email, store receipt, Aquarium content or free text is included. Review requests do not establish that a dialog was shown or an opinion published. The hosted privacy policy must disclose LogSnag before distribution. See [setup](revenuecat-setup.md).
