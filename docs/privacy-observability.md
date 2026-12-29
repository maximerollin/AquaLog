# Privacy-safe product observability

Aquagenda treats product telemetry, technical failure reporting, and voluntary
feedback as three separate channels.

## Product telemetry

`ProductEvent` is the only application-facing API. `ProductAnalyticsSchema`
encodes its closed categories and validates the resulting payload again before
an adapter can send it. Unknown event names, property keys, value types, and
category values fail closed. The schema contains no stable user or account ID
and no field capable of carrying water values, Aquarium names, email addresses,
photos, notes, observations, or other free text.

For shared Aquariums the schema has five events without properties, `invitation_shown`,
`invitation_accepted`, `member_left` (also when a Member declines to recover an Aquarium), `member_removed` and
`aquarium_recovered`; `activity_notifications_muted` with a closed `category` (`sessions`, `tasks`, `task` or `inhabitants`, never which Aquarium or Tâche), a paywall source `invitation`, and a yes/no `shared_aquarium` on `paywall_viewed` and `purchase_confirmed`. Nothing says who shares what or with whom.

The production application enables the PostHog Android adapter only when
`AQUALOG_POSTHOG_API_KEY` and a safe `AQUALOG_POSTHOG_HOST` are supplied through
Gradle properties or the environment. Otherwise it injects `DisabledProductTelemetry`.
The adapter disables autocaptured lifecycle/screen/replay data and every product
payload passes through `AllowlistedAnalyticsAdapter`. Keys are never repository secrets.

## Technical failures

`TechnicalFailure` accepts only a failure kind, a closed component, and an
optional closed synchronization category. `TechnicalFailureSchema` rejects any
additional context. Exception messages, URLs, identifiers, and user content are
not part of this contract.

Crashlytics initializes without a `google-services.json` only when all three
`AQUALOG_FIREBASE_APPLICATION_ID`, `AQUALOG_FIREBASE_API_KEY`, and
`AQUALOG_FIREBASE_PROJECT_ID` values are present. Missing configuration selects
`DisabledCrashReporter`. Manual reports contain only the closed failure kind,
component, and optional synchronization category; no user identifier is set.

## Voluntary feedback and reviews

Feedback uses `FeedbackGateway`, never `ProductTelemetry` or `CrashReporter`.
The dialog explains exactly what is submitted (message, type, app version, app
language and, from a species page, the species) and that a random device
identifier limits sends without an account; it states that Aquagenda never
attaches water values, notes, Aquarium names, photos, email address or
analytics identifiers. `DisabledFeedbackGateway` makes the missing delivery
integration visible and does not claim the message was sent. When
`AQUALOG_FEEDBACK_URL` (or the configured Supabase Edge URL) exists, the
dedicated `submit-feedback` function accepts the message, its type, the app
version, the app language and an optional species id, with or without an
account. With a Supabase session the database RPC limits submissions to three
per account/hour. Without one, the anonymous path goes through a service-role
RPC that limits to three per install id/hour and 100/hour overall; the install
id is a random identifier used only for that limit.

Review eligibility is stored locally. On the fifth calm new Session (no value out
of range, not a Cycling Aquarium; editing a Session never counts), then at most
every 30 days, Aquagenda asks for a review. The first time, a one-time
« Votre avis compte » dialog explains it and offers « Laisser un avis »
(which opens the Google Play page, not the In-App Review API) or « Plus tard »;
later 30-day requests call Google Play In-App Review directly. There is
no satisfaction pre-question. The request date is persisted before the native
request so recreation or retries cannot prompt repeatedly. Settings also offer
« Noter Aquagenda », which opens the store page. The review-flow LogSnag
event is unchanged.

## Operational notifications

LogSnag receives closed payment lifecycle categories from authenticated server webhooks, and review-flow request events, a first-install signal and closed usage events (onboarding completed, first and new Sessions, Tâches created or done, invitations shared or accepted, exports, paywall views with their closed source) from release builds outside Firebase Test Lab. Each also adds one to a global LogSnag Insights counter: trials started, paid annual subscriptions (direct or converted trials), lifetime purchases, review requests, installations and each usage event. The first-install signal is sent once per fresh install, never for an update or an Android backup restore, App events carry only the release channel. Sandbox payments send nothing. No account ID, email, store receipt, Aquarium content or free text is included. Review requests do not establish that a dialog was shown or an opinion published. The hosted privacy policy must disclose LogSnag before distribution. See [setup](revenuecat-setup.md).

## Activity push notifications (#102)

In a shared Aquarium, Firebase Cloud Messaging carries one data message per phone of every other participant when someone records a Session, completes a Tâche or adds or removes inhabitants, and to every Member when the owner deletes their account. A message holds only what the notification shows: the Aquarium's name, the participant's display name, the Tâche's title or the inhabitants' species and number, how many activities it groups, and the Aquarium's identifier, which opens it. It never holds an e-mail address, account ID, Measurement value or note. The server deletes each activity as it sends it, drops what could not be sent within an hour, and logs counts only. Each phone's FCM token is stored with its account until the app signs out, the account is deleted, or FCM reports the token gone. The hosted privacy policy must disclose Firebase Cloud Messaging before distribution.

On the phone, Firebase creates no token on its own (`firebase_messaging_auto_init_enabled` is off): a signed-in account asks for one after a sync, and signing out unregisters it, then deletes it. Push starts the same Firebase app as Crashlytics, so the manifest turns Crashlytics collection off by default (`firebase_crashlytics_collection_enabled`); only `createCrashReporter` turns it on, in release builds outside Firebase Test Lab, as before. The notification goes in its own channel, « Activité des participants », and is written in the phone's language from the message's fields.

PostHog events may include a closed `release_channel` category (local/internal/alpha/production). Debug and Firebase Test Lab disable both PostHog and Crashlytics adapters.
