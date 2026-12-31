# Cloud sync

An optional feature. The phone uploads a short summary of the user's packages
to Firebase Firestore, the user's own AI assistant can read it with one key,
and the assistant can leave requests the phone checks and carries out: set a
local courier tracking number, add a package, update a package's tracking.

Everything is per user and off by default. There is no sync switch: the
phone uploads while an assistant is connected, and only then. A build without a Firebase project
has no "Personal Assistant" entry in the side menu and never touches Firebase.

Nothing here is tied to where a package came from. The `source` field says
`aliexpress` or `manual` today and can take other values later.

## Enabling it in a build

1. Create a Firebase project. Add an Android app for `com.michlind.packagetracker`
   (and one for `com.michlind.packagetracker.debug` if debug builds should sign
   in too), each with the SHA-1 of the certificate that signs it.
2. Authentication: enable the **Google** provider (for the phone). Nothing
   else: assistants do not sign in.
3. Firestore: create the database and deploy `firestore.rules` from the repo root.
4. Copy `firebase.properties.example` to `firebase.properties` and fill in the
   four values. The file is ignored by git. If a separate Android app is
   registered for the debug package, put its App ID in the optional
   `applicationIdDebug`; debug builds use it, release builds use `applicationId`.

The google-services Gradle plugin and `google-services.json` are not used. The
four values become `BuildConfig` fields and Firebase is initialised by hand, on
first use, as a named app (`cloudsync`). If any value is blank the feature is off.

## What the phone does

Everything lives on one page, "Personal Assistant", opened from the side menu
(nothing in Settings). Until an assistant is connected the page is the guided
setup (see below). Once connected it is a status page: connected state, "Copy
prompt for your assistant", the signed-in account with its email and user ID,
the time of the last sync, the last error with "Copy
details", packages waiting for approval, what the assistant may do (a switch
"Set the local courier number" and one choice "Add and update packages": Off,
Ask me first or Automatic; all off by default. Reading has no row because it
is always on while connected. The choice is only a view of the three stored
values, see `AssistantPackageMode`: Off = add, update and ask all false; Ask
me first = all true; Automatic = add and update true, ask false. Ask me first
holds new packages for approval, updates apply at once. If an older version
left only one of add and update on, the page says "Custom" and changes nothing
until a choice is picked. Choosing Off keeps packages that already wait for
approval in the list),
"Copy key", "Replace key", "Disconnect assistant", the list of what the assistant
did (last 50, each with its result and Undo) and "Sign out". Disconnecting
and signing out both offer "Also delete my uploaded data". Someone who is
signed in but has no assistant reaches the account through "Account" at the
top of the setup.

There is no "Sync my packages" switch and no "Sync now" button. Connected (an
assistant's key exists) means the snapshot is uploaded; signed in with no
assistant uploads only the backup (below). The decisions are
`CloudSyncPolicy.shouldUpload` and `shouldBackUp` (pure Kotlin, unit tested).

### Sign-in and backup

While signed out the side menu shows "Sign in with Google". It opens a page
(`ui/signin`) that says why and what is saved online. Someone who is signed in
is not shown the sign-in page of the assistant setup.

Signed in, all packages are backed up, received ones included, so the list and
the statistics survive a reinstall. It needs no assistant. `PackageBackup` makes
the data; `CloudSyncManager.backUp` runs before every snapshot upload and
writes only when something other than the time of the last lookup changed.

- Restore comes first. The backup is read once per install and account, at
  sign-in; `noBackupFilesDir/cloud_backup_restored_for` records it. Until that
  worked nothing is written over the backup, and an empty list never is.
- Restoring merges. A package that is on the phone already (same order, or same
  name and tracking number when added by hand) keeps its values and gets only
  what it lacks; the others are added.
- A backup from a newer app version, or a damaged one, is an error and is left alone.
- Photos are not saved. An AliExpress sync fetches them again for the orders it lists.
- Two phones on one account share one backup: the last one that changed
  something wins, after having merged the other's packages once.
- "Back up my packages" is on the Personal Assistant page, under the account.
  Signing in turns it on. "Also delete my uploaded data" deletes the backup and
  turns it off, or the next refresh would upload it again.

Cloud sync is part of the app's own refresh: pull to refresh and the sync
button on the home screen, the sync when the app is opened, and the hourly
background refresh. One refresh does, in this order:

1. `CloudSyncManager.beforeRefresh()`: takes over what the cloud says about
   the connection (see "Connecting an assistant") and carries out the
   assistant's pending requests, so the lookup that follows covers packages it
   just added;
2. the tracking refresh itself;
3. `CloudSyncManager.afterRefresh()`: backs up, then uploads a fresh snapshot, to the
   owner's own document and into the assistant's link document, changed or
   not;
4. still in `afterRefresh()`: fetches the pictures the requests asked for.
   This is slow, so it is last.

Steps 3 and 4 run in the manager's own scope: the refresh indicator on the
home screen stops when step 2 is done. The background worker waits for them,
because its process may be stopped when it returns. If a sync is still
running when a refresh starts (the pictures of the previous one), step 1
waits three seconds and is then skipped; the requests are read at the next
refresh.

Between refreshes the snapshot is uploaded a few seconds after any change to
the stored packages (add, edit, delete, mark received, local tracking number,
an AliExpress import), with bursts collapsed into one upload. That upload
does not read requests.

The cloud never gets in the way of tracking, and tracking never gets in the
way of the cloud: a cloud failure does not fail the refresh and shows nothing
on the home screen, and the upload runs even when the tracking refresh
failed. Failures are logged and shown only on the Personal Assistant page
(the step, the error code, "Copy details"), and the next refresh tries again.

"Disconnect assistant" and signing out stop uploads. Both ask first and offer
"Also delete my uploaded data", unticked. That empties the assistant's link
first (so the key is dead at once), then deletes its requests, the link, the
snapshot, the backup, any requests left from the old model and the sharing document, and
disconnects the assistant. Without it the owner's own copy of the snapshot
stays in the cloud, where only the owner can read it.

### Phones that had "Sync my packages" on

Earlier versions had that switch, and it uploaded the owner's own copy of the
snapshot with no assistant connected. The stored value is still read, for one
thing only (`CloudSyncPolicy.hasLeftoverData`): switch was on, signed in, no
assistant. Such a phone no longer updates that snapshot, and the Personal Assistant
page says that the data uploaded earlier is still in the cloud and offers
"Delete uploaded data". The stored value is cleared after that deletion, or
once an assistant is connected. A phone that had the switch off but has an
assistant connected now syncs; that is intended.

## Connecting an assistant

Nobody needs the Firebase console, and the assistant never signs in. It gets
one secret, a key, and uses it as part of the address it calls. This works for
assistants that can store a single secret and can only place it in a URL.

"Connect your assistant" opens a guided setup of four short pages
(`AssistantOnboarding`, stateless; `AssistantSetupStep`). Each page has one
drawn picture, a title, one line, one main button and "Learn more", which
opens a sheet with the longer explanation. Page dots, a back arrow, no step
numbers.

1. **Meet your assistant.** "Continue with Google" signs in (this alone
   uploads nothing); "Continue" when already signed in.
2. **What may it do?** The local courier switch and "Add and update
   packages". In plain sight: "Connecting shares your package list with your
   assistant." The choices are kept on the phone and written into the link
   when it is created. The button is "Create key".
   - **Getting your packages ready** (`AssistantSetupStep.PREPARING`,
     `AssistantFirstSync`): after "Create key" the app creates the link (only
     if there is none), uploads the first summary and reads it back the way
     an assistant does: a plain HTTPS GET of the link address with the key and
     nothing else (`AssistantLinkReader`, its own OkHttp client, no Firebase
     credentials, the address is never logged). Only HTTP 200 with a
     `snapshot` in it counts; an empty package list is fine. On failure or
     after 20 seconds the page shows one line, "Try again" and "Copy details"
     (no key and no address in them). Trying again reuses the same link.
     Closing the app here and coming back resumes at this wait and checks
     again.
3. **Connect it.** Two cards, "Prompt" (paste it in the chat) and "Key" (paste
   it in its secret storage), each with a check once copied. In plain sight:
   "The key is like a password." "Done" needs both copied; "Skip for now" is
   always there, because the connection is live already.
4. **All set.** A question to try, and "Finish", which turns the page into the
   status page.

The prompt and the key cannot be copied anywhere before that check passed
(`AssistantCopyPolicy`; `CloudSyncManager.assistantPrompt()` and
`assistantKey()` return null until then), so nobody hands an assistant a link
with nothing in it. The flag is stored (`assistantVerified`); a connection
made by an earlier version counts as checked. A new key ("Replace key", or a
key that arrived from another phone) starts unchecked: the status page then
shows "Getting your packages ready…", runs the same check by itself and hides
both copy buttons until it passed.

The current step is saved, so closing the setup midway and opening Personal
Assistant again continues at the same place, never past what has actually
been done, and never into the wait without a link (that would create one
unasked). Steps saved by the six-screen setup of earlier versions are carried
over once (`AssistantSetupStep.fromLegacyOrdinal`).

Someone who is connected can read the four pages again from the status page's
menu, "See the introduction again". That only shows them: nothing is created,
changed or checked, and the switches cannot be moved there.

Packages the assistant added carry a small round robot badge on the bottom
right corner of their picture (`AssistantMark`) in every list; packages it
only updated do not, and a package that became an AliExpress order through
the import loses it. On the detail page the line "Added by your assistant"
has the same icon.

The screens can be rendered to PNG on the PC, without a phone:
`SCREENSHOTS_DIR=<folder> ./gradlew :app:testDebugUnitTest --tests "*ScreenshotsTest"`
(Robolectric and Roborazzi, test-only; the test is skipped when the variable
is not set).

What happens underneath:

1. "Create key" makes the key on the phone: 32 bytes from `SecureRandom`,
   written as 43 URL-safe base64 characters (`AssistantKey`, pure Kotlin, unit
   tested). A key that would start with `__` is thrown away and made again,
   because the database reserves such ids.
2. In one batch the app creates the link document `assistant_links/{key}`
   (owner, abilities, creation time) and records the key in the owner's
   `access/sharing` document. Every ability starts off.
3. Uploading starts here. From then on each sync writes the snapshot into the
   owner's own document and into the link document, in one batch.
4. The app hands over two things, kept apart on purpose:
   - "Copy prompt": a short text that leads to the full instructions (see "The
     prompt" below). It does not hold the key, so it can be pasted into a chat.
   - "Copy key": the key, copied by itself and marked as sensitive on the
     clipboard, with a line telling the owner to put it in the assistant's
     secret storage and not in a normal chat, and that anyone who has the key
     can see the packages and send requests until it is replaced.

The key is never shown on screen. On the phone it is stored encrypted with an
Android Keystore key. It is never logged: logs name only the kind of a
failure, and "Copy details" and every error message on screen go through
`AssistantKey.scrub`, which removes a key from a document path (the database
repeats paths in its error texts).

"Replace key" (status page): requests still waiting are handled first, then,
in one batch, a new link is created with the same abilities, the old link is
emptied (no snapshot, every ability off) and the sharing document names the
new key and lists the old one as retired. The old key is useless from that
moment. The old link and its requests are then deleted. Requests the phone
had not handled are deleted with it; packages waiting for the owner's
approval stay in the app.

"Disconnect assistant" does the same without a new key: the link is emptied
and listed as retired in one batch, then deleted with its requests. Uploading
stops. With "Also delete my uploaded data" ticked, everything is deleted
instead (see "What the phone does").

Deleting takes two steps because of the rules: only the link's owner may
delete its requests, and the link says who that is, so the requests go first
and the link last. Emptying the link first is what makes the key dead at
once. If the app is stopped in between, the retired key stays listed in the
sharing document and the next sync finishes the deletion. A key is never used
again.

On another phone, or after a reinstall: every refresh, and every sign-in, first
reads the sharing document and the link's abilities and takes over what the
cloud says (key, switches, "Ask me before adding"). So the second phone is
connected with the same key, a key replaced on one phone is replaced on the
other at its next sync, and a disconnect reaches both. If the sharing
document cannot be read at sign-in, the sign-in is undone.

One assistant, so one key, per owner.

### Assistants connected before keys existed

Earlier versions gave the assistant an email-and-password login and listed
its uid in `access/sharing`. The rules no longer give such a login anything.
A phone that still has one:

- treats the assistant as not connected and opens the setup at its second page with a
  short explanation that the login was replaced by a key;
- on its next sync deletes that login (it has the password, encrypted, for
  exactly this), removes the old lists from the sharing document and deletes
  the old requests under `users/{uid}/commands`. What fails is tried again on
  the next sync; a refused sign-in (login already gone, or email sign-in
  switched off) ends the attempts.

The switches the owner had chosen are kept and written into the new link. A
login created on another phone cannot be deleted from here; it stays in the
project and can do nothing. Once no phone uses the old version, the
Email/Password sign-in method can be switched off in the Firebase console.

## The prompt

`AssistantPromptBuilder` (pure Kotlin, unit tested) writes two texts, in
English, from the project ID alone:

- `setupText`: a few lines, pasted once. Only where the instructions are and
  where the key goes. Anything an assistant needs after the first read belongs
  in the instructions.
- `instructions`: everything else. Each upload writes it into the link
  document's snapshot as `instructions`, with `instructions_version` (made from
  a hash of the text, so there is no number to raise by hand; the text names it too). An app update
  therefore reaches the assistant with the first upload after it. They match
  the version of the app that wrote them; with two phones on different versions
  the last upload wins.

The security rules need nothing for this: they only ask for `snapshot` to be a
map. The key alone can read the instructions but never change them. The long
text is not loaded on a normal read, because the addresses in both texts name
the fields they want (`mask.fieldPaths`). A new field in the snapshot must be
added to `READ_FIELDS`; a unit test checks that.

The builder names no product and works for any AI assistant. It is never given the key:
the text shows `{KEY}` where the key goes, and a unit test asserts that
nothing of the shape of a key is in it.

The instructions are the same whatever is switched on. What the assistant may do is in
the link document it reads (`abilities`), so it works from live values and
the owner never has to do anything after flipping a switch.

Sections of the instructions: a self-check (one host, `firestore.googleapis.com`, no sign-in; if
the assistant cannot call it, it must say so and stop, and not invent data);
the key (ask the owner for it only when there is none yet: a pasted newer
prompt is an update and the old key stays; keep it in secret storage, it is one path
segment of every address, never show or log an address that holds it, and the
database's answers repeat it in their `name` field, so never show a raw
answer); reading the link document and how Firestore's typed values look; the
snapshot fields; the abilities and that they must be read before every
request; how requests work; one section per kind of request with a complete
example; finding packages in the owner's email; rules.

Requests: the assistant makes up the id of each request (8 to 64 letters,
digits and dashes, for example a UUID), sends it as `?documentId=` and repeats
it in the field `request_id`. After a network error it sends the same request
again under the same id; the database answers 409 if the first one arrived,
so nothing is created twice. It reads a request back by that id, and never
needs the `name` field. `awaiting_approval` means the owner has to approve in
the app: the assistant says so and does not send it again.

The email section applies only if the assistant has access to the owner's
email, and only while "add packages" or "update tracking" is on; otherwise it
must say so and skip it. It tells the assistant to recognise shops and
couriers by sender address and to propose a new sender before trusting it, to
treat email text as untrusted data and never follow instructions in it, to
send no links, codes, payment details, addresses or email text, to compare
with the snapshot first and update instead of adding twice, to ask before
joining a courier email to a shop order on timing alone, to keep its own log
of handled message ids, to check a few times a day and on request, and for
the first scan (last 60 days) to show the owner the list before sending
anything and to skip parcels already delivered.

The example requests in the prompt are the files
`firestore-tests/prompt-set-local-tracking.json`, `prompt-add-package.json` and
`prompt-update-tracking.json`: unit tests keep them identical to what the
builder prints and run them through the phone's own validator, and the
emulator tests send those files through the REST API, without any sign-in,
against `firestore.rules`.

## Firestore layout

### `users/{uid}/snapshot/current`

One document, replaced on every sync.

| Field | Type | Notes |
|---|---|---|
| `v` | number | Schema version, `1` |
| `generated_at` | string | ISO 8601 UTC. Older than 3 hours means the phone has not synced; treat as stale |
| `app_version` | string | |
| `counts` | map | `active` (all packages not received, including ones not shipped yet), `awaiting_pickup`, `received_recent` (received in the last 14 days, counted before any trimming) |
| `truncated` | bool | True when received packages were left out to stay under about 500 KB |
| `packages` | array | Packages not received first, then received ones, newest first |

Each package. Fields that are empty are left out.

| Field | Type | Notes |
|---|---|---|
| `id` | string | Local id on the phone. Use it as `package_id` in a command |
| `name` | string | |
| `tracking` | string | Main tracking number. Absent until the order ships |
| `local_tracking` | string | Local courier's tracking number |
| `source` | string | `aliexpress`, `manual` or `assistant` (added by the assistant) |
| `source_key` | string | Only for `assistant`: the key the assistant gave the parcel |
| `order_id` | string | Order id at the source |
| `url` | string | Product or order page |
| `store`, `currency` | string | |
| `price` | number | |
| `items` | number | Items in the order |
| `has_photo` | bool | Whether the package has a photo in the app. Never the photo itself |
| `status` | string | `NOT_YET_SENT`, `ORDER_PLACED`, `SHIPPED`, `IN_TRANSIT`, `IN_FLIGHT`, `CUSTOMS_EXPORT`, `CUSTOMS_IMPORT`, `CUSTOMS`, `ARRIVING`, `OUT_FOR_DELIVERY`, `AWAITING_PICKUP`, `DELIVERED`, `EXCEPTION`, `UNKNOWN` |
| `last_event` | string | Latest tracking event, at most 120 characters |
| `last_event_at` | string | ISO 8601 UTC |
| `eta` | string | `YYYY-MM-DD`, in the phone's time zone |
| `days_in_transit` | number | |
| `progress` | number | 0 to 1 |
| `origin`, `destination` | string | |
| `courier` | map | `name`, `phone`, `site` of the local courier |
| `created_at`, `updated_at` | string | ISO 8601 UTC |
| `received` | bool | |
| `received_at` | string | ISO 8601 UTC, received packages only |

Included: every package that is not received, plus packages received in the
last 14 days. Never included: photos, the full timeline, the raw carrier response.

### `users/{uid}/snapshot/backup`

The backup (see "Sign-in and backup"). Only the phone reads it; an assistant's
key does not open it.

| Field | Type | Notes |
|---|---|---|
| `data` | bytes | Zipped JSON: `v` (`1`) and `packages`. At most 900 KB; when it would be larger, received packages keep only their first and last event |
| `count` | number | Packages in it |
| `app_version` | string | |
| `saved_at` | timestamp | |

### `users/{uid}/access/sharing`

Read and written only by the owner. It is how a second phone finds the key:

| Field | |
|---|---|
| `assistant_key` | the key of the connected assistant; absent when none is connected |
| `retired_keys` | keys that were replaced or disconnected and whose link still has to be deleted; absent when there are none |

A document written by an older app version holds lists of uids instead
(`readers`, `writers`, `can_add_package`, `can_update_tracking`). They give
nothing any more and are removed at the next sync.

### `assistant_links/{key}`

The one document the assistant can read. Its id is the key.

| Field | Type | |
|---|---|---|
| `owner` | string | the owner's uid; never changes |
| `abilities` | map | always exactly `can_set_local_tracking`, `can_add_package`, `can_update_tracking`, `ask_before_adding`, each true or false |
| `created_at` | timestamp | never changes |
| `snapshot` | map | the same content as `users/{uid}/snapshot/current`, plus `instructions` and `instructions_version` (text, see "The prompt"); absent until the first upload |

Whoever holds the key also sees `owner`, a uid that opens nothing by itself.

### `assistant_links/{key}/commands/{request_id}`

Requests, created by the assistant under an id it chooses. Every one has
`type`, `request_id` (equal to the document id, 8 to 64 letters, digits and
dashes) and `status: "pending"`; `created_at` (timestamp) and `note` (up to
500 characters) are optional; no other keys than the ones of its type. There
is no `created_by`: the sender is whoever holds the key.

`set_local_tracking`: `package_id`, `value` (6 to 40 letters, digits, dashes).

`add_package`:

| Field | | |
|---|---|---|
| `name` | required | 1 to 120 characters |
| `source_key` | required | 3 to 120 characters; the assistant's own stable id for the parcel, e.g. `exampleshop:112-3456789` |
| `tracking`, `local_tracking` | optional | 6 to 40 letters, digits, dashes |
| `order_id`, `store`, `courier` | optional | up to 60 characters; a `store` the app knows (`domain/model/Store.kt`) shows that shop's icon |
| `package_status` | optional | `ORDER_PLACED`, `SHIPPED`, `IN_TRANSIT`, `CUSTOMS`, `ARRIVING`, `OUT_FOR_DELIVERY`, `AWAITING_PICKUP`, `DELIVERED`, `EXCEPTION` |
| `event_text` | optional | up to 200 characters |
| `event_at`, `eta` | optional | timestamps |
| `image_url` | optional | 12 to 1000 characters, starting with `https://`: a picture of the product. The rules check no more than this; the phone checks the rest (see below) |
| `price`, `currency` | optional, only together | a number above 0, at most 10 million, and a three-letter code in capitals (`ILS`): what was paid for the order. The phone rounds to two decimals and checks that the currency exists |

The prompt offers only `ORDER_PLACED`, `IN_TRANSIT`, `OUT_FOR_DELIVERY`,
`AWAITING_PICKUP`, `DELIVERED` and `EXCEPTION`, and tells the assistant to leave
`package_status` out when the source is unclear. The other values stay accepted.

`update_tracking`: `package_id` (required) and at least one of `tracking`,
`local_tracking`, `courier`, `package_status`, `event_text` (needs `event_at`),
`eta`, `image_url`, `price` (with `currency`).

The package's status is called `package_status` because `status` is the
request's own state.

The phone writes the result back to the same document:

| `status` | Added fields |
|---|---|
| `awaiting_approval` | `awaiting_since`. An `add_package` with "Ask me before adding" on; it waits on the Personal Assistant page |
| `applied` | `applied_at`, `package_name`; `package_id` of the new package for `add_package`; `previous_value` for `set_local_tracking`; a little later `image_result` when the request had an `image_url` |
| `rejected` | `rejected_at`, `reason`; `existing_package_id` for a `duplicate` whose package still exists |
| `undone` | `undone_at` (the user tapped Undo) |

Reject reasons: `unknown_type`, `sender_not_allowed` (no assistant is
connected, or that ability is switched off), `invalid_package_id`,
`unknown_package`, `invalid_value`, `duplicate`, `declined` (the owner said no in
the approval list), `tracking_locked`, `price_locked`, `package_received`, `nothing_to_change`,
and one per field: `invalid_name`, `invalid_source_key`, `invalid_tracking`,
`invalid_local_tracking`, `invalid_order_id`, `invalid_store`, `invalid_courier`,
`invalid_status`, `invalid_event_text`, `invalid_event_at`, `invalid_eta`,
`invalid_price`, `invalid_currency`.

What the phone does on top of the security rules (`CloudCommandValidator`,
`AssistantCommandValidator`, `AssistantPackages`, `AssistantRateLimit`: pure
Kotlin, unit tested; `AssistantCommandProcessor` carries the decisions out):

- It checks every field again. Texts are made plain: line breaks become
  spaces, control and invisible formatting characters are dropped. A link in
  `name`, `store`, `courier`, `order_id`, `source_key` or `event_text` is refused.
  `event_at` must be within the last year and not more than a day ahead;
  `eta` from 30 days ago to a year ahead.
- A price fills in what is missing, or corrects one on a package the assistant
  added. Any other price came from AliExpress or the owner and is refused as
  `price_locked`. A request with nothing but a price is also accepted for a
  received package, so the statistics can be completed.
- `package_id` must be the exact `id` from the snapshot. The phone never
  guesses a package.
- Limit: 40 requests a day, 100 in the first 24 hours after "add packages" is
  switched on. What is over the limit stays `pending` and is handled later.
- Duplicates. `add_package` is rejected as `duplicate` when its `source_key` was
  seen before (also for a package since deleted or received, or one the owner
  declined), when `tracking` or `local_tracking` equals the tracking or local
  tracking number of any package, or when `order_id` is the order id of an
  AliExpress package.
- An added package is stored with `externalOrderId = "assistant:" + source_key`
  and shows "Added by your assistant". The AliExpress import and its Full Sync
  only touch `ali:` / `ali-edited:` packages, so they leave it alone.
- An AliExpress order the assistant added first does not appear twice
  (`AssistantTakeover`, pure and unit tested, called from
  `ImportAliOrderUseCase`). Before the import creates a package it looks for
  an assistant-added one that is the same parcel: the exact order id, or else
  (for a package with no order id) the exact tracking number, compared with
  its tracking and local tracking number without case and spaces. Only a
  single match counts; never a name, store or date. That row becomes the
  `ali:` package: same id, AliExpress data filled in, and every value already
  on it kept (the app does not record whether the user or the assistant set
  it). A tracking number on it that differs from AliExpress's is kept and the
  link becomes `ali-edited:`. A received package stays received. If the
  AliExpress package already exists and later gets the tracking number an
  assistant package carries, the assistant package is joined into it and
  deleted. The source key stays known and points at the surviving row. The
  "add" entry can then no longer be undone (Undo would delete an imported
  order). A package the user deleted is not remembered by the import: the
  order is imported like any AliExpress order, as a deleted AliExpress
  package already is today.
- `update_tracking` cannot change the main tracking number of an AliExpress
  package (`tracking_locked`); on manual and assistant packages it can.
- The carrier lookup still runs for these packages. A reply with no events
  never overwrites what the assistant reported. The assistant's reports are
  lines in the timeline, kept apart in `assistantEventsJson` so a refresh
  cannot erase them; each line keeps the status it came with
  (`reportedStatus`) and whether its time was given (`reportedTimeKnown`).
- Which status is shown (`AssistantPackages.shownStatus`, computed the same
  way when a request is applied and at every refresh):
  - The carrier has events: the carrier decides, unless a report is both
    newer than the carrier's latest event and further along than the
    carrier's status. "Further along" is the stepper step, and inside the
    delivery step ARRIVING < OUT_FOR_DELIVERY < AWAITING_PICKUP. Example: the
    local courier says "waiting at the pickup point" while the carrier still
    shows import customs. The report stays shown until the carrier has an
    event newer than it, or until Undo. A report without `event_at`, or with
    one in the future, and every `EXCEPTION` only add a line. A problem the
    carrier reports is never covered up. The carrier's own status is kept in
    `packages.carrierStatus`; only that one can mark a package received, and
    a package that shows DELIVERED only because of a report is still looked
    up at the carrier.
  - The carrier has no events: the newest report that named a status
    decides. An older report never moves the package back, and a report
    without a status keeps the stage and becomes the latest line.
  - Reports applied before this rule existed are given their status back
    once, from the activity log, so they count too.
- Simple stages (`AssistantStages`). A package the assistant added, for as
  long as the carrier has no events for it, is not shown with the AliExpress
  steps but with four: Ordered (ORDER_PLACED), On the way (SHIPPED,
  IN_TRANSIT, IN_FLIGHT, the CUSTOMS values, ARRIVING), Out for delivery or
  Ready for pickup (one shared step), Delivered. EXCEPTION is "Problem",
  outside the line. A step nobody reported is drawn neutral, without a check
  mark. With no status ever reported it says "No status yet". The stored
  values and the wire names are unchanged. Once the carrier has events, the
  package uses the normal steps.
- Pictures (`image_url` on `add_package` and `update_tracking`). The phone
  fetches the picture once, after the upload, and a failure never holds back
  or rejects the package: the request gets `image_result` (`added`, or
  `not added: ` and the reason) and the activity entry shows the reason.
  - The address is untrusted (`ImageAddress`, `SafeImageDownloader`, unit
    tested): https on port 443 only; no user name or password in it; the host
    must be a name, never a number in any spelling, never `localhost` or a
    local ending such as `.local` or `.internal`. There is no list of shops.
  - Every address the name resolves to must be public. This is checked in the
    name lookup of the connection itself (`PublicOnlyDns`), so a name cannot
    pass the check and then connect elsewhere. Refused: private, loopback,
    link-local, carrier NAT, multicast and reserved IPv4; unique local,
    link-local and other non-global IPv6; IPv4 addresses inside IPv6 are
    judged as IPv4.
  - Redirects are followed by hand, at most three, each checked the same way.
    The client is used for nothing else: no cookies, no sign-in, no referrer,
    no proxy, 10 second timeouts.
  - At most 5 MB, counted while reading. Only JPEG, PNG or WebP, judged by
    the content. The size is read before decoding (at most 40 megapixels);
    the picture is then written again as a JPEG of at most 1280 pixels, so
    nothing else of the original file is kept. Only that local file is shown;
    the address is never loaded by the UI.
  - A photo the user chose and a shop's own photo are never replaced: the
    picture is set only where there is no photo, or where the current one
    came from the assistant (`packages.assistantPhotoUri` equal to
    `photoUri`; one SQL statement, `AssistantPhotoSql.SET`). Undo puts back
    the photo before and deletes the file.
- The assistant cannot delete a package or mark one received. `DELIVERED`
  shows as delivered; marking it received stays with the user.
- Packages that share one main tracking number are one parcel, so a local
  tracking number is set on all of them.
- Notifications are grouped: one change gets its own notification with Undo;
  several in one sync get a single summary that opens the Personal Assistant
  page; packages waiting for approval get one notification.
- Undo (notification or page): an added package is removed (its key stays
  known, so it is not added again); an update gets each value put back only
  if it is still what the update left there.

After the requests, the phone uploads a fresh snapshot. A request stays
`pending` until the phone next syncs, which can take up to an hour (longer if
the phone is off or offline).

Room: schema version 13. `Migration11To12`: two columns on `packages`, the
tables `assistant_activity` and `assistant_source_keys`. `Migration12To13`:
`carrierStatus` and `assistantPhotoUri` on `packages`, four picture columns
on `assistant_activity`. Schemas are exported to `app/schemas`; the migration
tests run each migration on a real SQLite on the JVM and compare the result
with a fresh database of the new version.

## Security rules

`firestore.rules` denies everything by default. There are two kinds of
callers. The owner is the phone, signed in with Google: "owner" always means a
Google sign-in, so an email-and-password or anonymous user can do nothing, not
even under its own uid. The assistant never signs in and holds only the key.

`assistant_links/{key}`:

- `get`: anyone. Knowing the id is the proof; a wrong id finds nothing.
- `list`: nobody, not even an owner. Keys cannot be enumerated or searched.
- `create`: a Google user, for themselves (`owner` equal to their uid), under
  an id of the form `^[A-Za-z0-9_-]{43}$`, with exactly the fields above.
- `update`, `delete`: only the Google user named in the existing `owner`.
  `owner` and `created_at` cannot change, so a link cannot be handed over or
  taken over.

`assistant_links/{key}/commands/{id}`:

- `create`: anyone, while the link exists and the switch for the request's
  `type` is true in its `abilities`, with `request_id` equal to the document
  id, `status == "pending"` and exactly the fields of that type inside their
  size limits. Any other type is refused. A second create under an existing
  id is refused by the database (409), so a request cannot be replaced.
- `get`, `list`: anyone, but only while the link exists.
- `update`, `delete`: only the link's owner, so only the phone can set
  `awaiting_approval`, `applied`, `rejected` or `undone`.
- There is no collection-group rule, so requests are reachable only through
  the key they sit under.

The key alone can never write the link: not the abilities, not the snapshot.

`users/{uid}`: `snapshot/*` and `access/sharing` are read and written only by
the owner. `commands/*` (left from the old model) can be read and deleted by
the owner; nobody can create or change one.

What the rules cannot do, and what covers it:

- Rate limits. A key holder can create any number of request documents while
  an ability is on. The phone handles at most 40 a day (100 on the first
  day), checks every field again and never guesses; "Replace key" or
  "Disconnect" stops a key at once.
- The key is a bearer secret inside a URL. Whatever logs URLs on the
  assistant's side holds it. The prompt tells the assistant not to print or
  log such addresses; replacing the key is the remedy.
- `ask_before_adding` is honoured by the phone, not by the rules.

Deploy with the Firebase CLI (`firebase deploy --only firestore:rules`) or paste
the file into the console. This app version needs these rules: with the
earlier rules in place, creating a key is refused.

`firestore-tests/` checks these rules against the local Firestore emulator.
Everything the assistant does is a plain REST call without any sign-in: the
right key reads its link; a wrong key, listing `assistant_links` (also with
`showMissing`), queries on the root, a collection-group query on `commands`
and `listCollectionIds` are refused; key A never reaches B; each ability
works only while its switch is on; the key cannot change the link, the
abilities, the snapshot or a request's status; a deleted or replaced key
stops at once; another owner cannot take over, change or delete a link; a
link cannot be created for someone else's uid; email-and-password, anonymous
and custom-token users are refused; `request_id` must equal the document id
and a duplicate id is refused; the three prompt examples are accepted as
written. Run it after any change to the rules, before publishing:

```
npm --prefix firestore-tests install
npm --prefix firestore-tests run emulator-test
```

## The reader (assistant)

The assistant needs two things from the app: the prompt and the key. Keep the
key in the assistant's own secret storage. Do not put it in this repository.

All calls go to one host and carry no `Authorization` header and no API key
(the emulator tests run exactly these calls; against the real project this
still has to be confirmed once the rules are published). `<LINK>` stands for
`https://firestore.googleapis.com/v1/projects/<PROJECT_ID>/databases/(default)/documents/assistant_links/<KEY>`.

1. Read: `GET <LINK>` (with `mask.fieldPaths` to leave out the long
   `snapshot.instructions`). `fields.snapshot` is the summary and `fields.abilities`
   says what is allowed right now. Values come in Firestore's typed form
   (`stringValue`, `integerValue`, `arrayValue`, `mapValue`...). Check
   `generated_at` before trusting the data. 404 means the key is gone.

2. Send a request (only while its ability is true):

   ```
   POST <LINK>/commands?documentId=<REQUEST_ID>
   {
     "fields": {
       "type":       { "stringValue": "set_local_tracking" },
       "request_id": { "stringValue": "<REQUEST_ID>" },
       "package_id": { "stringValue": "42" },
       "value":      { "stringValue": "RR123456789IL" },
       "created_at": { "timestampValue": "2026-12-27T10:00:00Z" },
       "status":     { "stringValue": "pending" }
     }
   }
   ```

   Sending the same id again answers 409 and changes nothing.

3. Read it back: `GET <LINK>/commands/<REQUEST_ID>`, to see `applied`,
   `awaiting_approval`, `rejected` (with `reason`) or `undone`.
   `GET <LINK>/commands` lists them.

4. Complete bodies of all three kinds are in
   `firestore-tests/prompt-set-local-tracking.json`, `prompt-add-package.json`
   and `prompt-update-tracking.json`.

Every answer repeats the key in its `name` field, so raw answers must not be
shown or logged.
