# Architecture

The application remains a single Android application module written in Java. The refactor separates
state, persistence, presentation, graph calculations, integrations, and protocol logic while
retaining the existing fragments and XML layouts.

## Application state and persistence

`AppStateViewModel` is the lifecycle-aware entry point used by activities and fragments. It delegates
all model lookup and mutation to the process-wide `AppRepository`; UI classes do not read or replace
data files directly. Initial/recovery loading and document-provider operations run on one ViewModel
I/O executor. Replayable load state lets restored editor views defer model binding without blocking
the main thread, while typed one-shot operation results are delivered to the current view lifecycle
after rotation or navigation. The repository owns the committed in-memory records and returns
detached copies to callers. It captures mutation inputs at submission, checks them against current
state on one executor, and publishes records only after persistence succeeds.
`AppStateViewModel` delivers `AppRepository.MutationCallback` results on the main thread.

Three codecs define the persisted JSON contract:

- `UserJsonCodec` reads and writes the `users` JSON array.
- `WeightJsonCodec` reads and writes the `history` JSON array.
- `GoalJsonCodec` reads and writes the `goals` JSON array.

`AtomicJsonFile` writes UTF-8 data through a `.tmp` file, keeps a `.del` rollback file during
replacement, synchronizes the file descriptor, and recovers interrupted replacements on the next
read or write. `AtomicJsonDataset` holds the same lock for ordinary reads, writes, recovery, and
multi-file commits, so readers wait for restore or rollback to finish. Committed weight and goal
lists maintain per-profile indexes. The weight screen uses the selected profile's ordered index to
find the latest weight and the newest comparison at a different timestamp. See the
[repository performance protocol](repository-performance.md) for release-device measurements.

## UI boundary

`MainActivity` owns the activity-scoped `AppStateViewModel`. `NavigationDestination` maps stable
drawer resource IDs to titles and Fragment factories, while `AppHost` is the narrow navigation and
shared-action-bar contract exposed to Fragments. On recreation, the restored Fragment determines
the checked drawer row and toolbar title. The repository persists selection by UUID.
`UserSpinnerController` uses the clicked search result's UUID, including when profiles share a name.

Fragments render state and forward user actions. Generated View Binding objects belong to the view
lifecycle and are cleared in `onDestroyView`. RecyclerView adapters own list snapshots and use typed
row bindings. The user, goal, and weight editors submit detached drafts and separate baselines.
Profiles are matched by UUID, weights by `(uuid, date)`, and goals by `(uuid, start_date, type)`.
The repository rejects stale edits and destination-key collisions where those keys can change.
The weight editor also preserves its working copy and baseline across recreation.

History-row expansion is keyed by the exact persisted `(uuid,date)` identity rather than adapter
position. Replacement prunes only identities no longer present, so deletion, insertion, and reorder
cannot transfer expansion to another measurement. Collapsed rows bind only their header; opening a
row uses an expansion payload to bind details without recomputing the header.

## Measurement presentation and conversion

`Metric` is the authoritative read-only definition of supported measurements. `MassConverter` and
`LocalizedNumberParser` are Android-independent conversion and strict localized-input boundaries.
`MeasurementPresentationFactory` constructs reusable display models consumed by weight cards and
history rows. `EditableWeightMetric` supplies editor-only setters and input policy without adding UI
mutation concerns to `Weight`.

`User` stores height in hundredths of a centimeter and tracks the height display unit separately.
This preserves exact whole-inch input and supports the legacy metric and imperial JSON fields.
Profile age is calculated from birthdate. Profile lists use today's age, ANT profile pages use
the age when the profile is sent, and new measurement records use the measurement date.

Segment presentation treats fat percentage, derived fat mass, and muscle mass as distinct primary
value kinds. Fat uses the profile's percentage/mass preference when available; muscle remains the
secondary value when both exist and becomes primary only for a muscle-only segment. Availability is
fat-or-muscle, and trend comparison always uses the same value kind on both measurements.

The goal selector builds its typed choices and localized labels from `Metric.goalMetrics()`.
`GoalValueDefinition` derives layout mode, precision, unit labels, and canonical conversion from
`Metric`, and two `GoalValueInput` controllers bind the start and end subviews. `GoalProgress`
calculates total/on-track values without Android dependencies and represents a missing current
measurement explicitly. Goal rows refresh the latest measurement with
each selected profile and omit on-track values for inactive or invalid date ranges. Persisted mass
values remain canonical kilograms.

## Graph boundary

`GraphPeriod` defines period menu IDs, viewport spans, and availability rules. `GraphsFragment`
holds typed `Metric` and `GraphPeriod` selections and stores their enum names in preferences.
Recognized legacy integer resource IDs migrate on read. Unknown values resolve to Weight and Month.
`GraphSeriesBuilder` operates on chart-independent `GraphPoint` values and owns raw point selection,
exponential rolling averages, interpolated visible-window averages, and goal filtering. The period
sets the initial viewport and averaging window. Historical points stay available for panning.

## Backup boundary

`BackupArchive` is the only ZIP implementation. It owns the fixed `users`, `history`, and `goals`
entry definition, compression, buffering, transferred-stream closure, JSON/path validation, and a
50 MiB aggregate uncompressed-data limit. Restore requires all three entries and decodes each with
its production codec before persistence. `AtomicJsonDataset` journals the prior generation and
rolls back all three files after a write failure or interrupted process. Backup snapshots, restore
commits, delete-user commits, and ordinary writes share the repository's single executor, preventing
mixed-generation archives and interleaved dataset replacement. Fragments only launch document
pickers through Android's Activity Result APIs and pass the selected URI to the ViewModel. The ViewModel
creates/opens provider documents and performs backup, restore, and CSV encoding on its I/O
executor; a success event is emitted only after the writer flushes and closes cleanly.

`ForegroundUploadManager` is retained by the activity-scoped ViewModel and owns one executor,
cancellation, immutable progress state, and one-shot results. It uses application context for file,
repository, and formatting work and holds only a weak reference to the current Activity for
interactive MFA. `MainActivity` renders a replaceable cancelable progress dialog and
the final result, so rotation does not duplicate work or strand completion on the old Activity. Pure
FIT construction and message formatting remain in `FitFileFactory` and
`MeasurementTextFormatter`.

## Garmin boundary

The foreground composition root is `GarminForegroundSession`. It constructs and connects:

- `GarminHttpClient` for HTTP requests, redirects, cookies, and response decoding;
- `GarminAuthenticator` for SSO, MFA, service-ticket exchange for DI OAuth2 tokens, and renewal;
- `GarminTokenStore` for repository-backed credential updates and refresh scheduling;
- `GarminWeightService` for FIT upload and weight-history download;
- `DialogMfaCodeProvider` for the replaceable Android MFA interface.

Each `GarminHttpClient` owns a private cookie jar. Redirects are followed explicitly with a
ten-hop bound. Each client stores and replays cookies from intermediate responses. Before a
credential sign-in, `GarminAuthenticator` calls the transport's `resetSession()` so the login starts
with an empty session.

Notification autofill is registered only while the Garmin MFA input dialog is visible. The listener
requires a Garmin keyword in the notification title or content, rejects notification timestamps
older than the request, and delivers at most one code through that request-specific registration.
Manual entry remains available regardless of notification source or listener access. Interrupting
the waiting worker or destroying the host Activity closes the prompt and its registration.

`SecurityProviderPreflight` is the single API 23–28 `ProviderInstaller` boundary. The
activity-scoped `SecurityProviderCoordinator` runs it off the main thread, retains pending upload,
history, or credential-test actions, and publishes one repair request to `MainActivity`'s Activity
Result launcher. A successful repair rechecks the provider and resumes each still-current action
once; cancellation, unavailability, or a second repair result fails safely. Background renewal uses
the same preflight directly and maps any non-ready outcome to the job scheduler's retry policy.

`UploadCoordinator` invokes the foreground session synchronously on the executor owned by
`ForegroundUploadManager`. Background access-token renewal uses
`GarminTokenRefreshJobService` and the same authenticator with a non-interactive MFA provider.
Renewal requires a saved DI refresh token and client ID. Legacy OAuth1 credentials require a fresh
interactive sign-in. `GarminTokenStore` persists a complete `DiTokenSet` only while the profile's
saved login and tokens match the session that started the request. A superseded renewal leaves the
current credentials and schedule intact. Foreground saves request scheduling after commit.
Background renewals mark the running job finished before replacing it with the next refresh.
`GarminTokenRefreshScheduler` defines JobScheduler IDs and renewal timing.

Interactive history download is owned by `GarminHistoryDownloadCoordinator`, which observes the
History view lifecycle and owns its executor, cancellation, notification channel, progress updates,
and main-thread result delivery. Leaving the History view cancels the task and removes its pending
callbacks and notification. `GarminHistoryImporter` parses the response and deduplicates candidates
against the profile snapshot from the start of the download. At commit time, `AppRepository`
rechecks those candidates against the latest committed history for that profile and writes only
when the batch adds records. Existing measurements take precedence at the same timestamp, so
edits made during the download survive. Both checks use per-profile date buckets. Notification
progress is emitted only when the whole-number percentage changes.

## ANT boundary

`AntServiceClient` owns Android service discovery, binding, the ANT data broadcast receiver,
channel commands, and idempotent cleanup. It forwards incoming protocol messages without holding a
Fragment or Activity.

`AntMessageParser` validates and decodes weight, composition, segment, and ANT common-data pages.
Common pages 0x50–0x52 populate an `AntDeviceInfo` snapshot with manufacturer, product, revision,
serial-number, operating-time, voltage, and battery-status fields when broadcast by the scale.
`AntWeightSession` is the Android-free protocol state machine. `AntWeightController` coordinates
the service, applies timeouts, and persists protocol-complete measurements, including completed
weight-only readings. The controller retains the final outcome until an `AntWeightListener` can
receive it once. Successful saves enable editing or upload, and a failed save clears the reading.
The activity-scoped ViewModel owns the controller across Activity recreation. `WeightFragment`
reattaches for the selected profile. The weight screen displays received scale information from
the running or retained controller.

Built-in ANT support does not depend on USB. External ANT adapters use Android USB host mode, which
is advertised as an optional capability so distribution does not exclude built-in-ANT devices.
In-process networking is HTTPS-only; browser fallbacks for ANT service installation also use HTTPS.

## Persisted-data compatibility

The internal filenames and JSON structures are intentionally unchanged. Backups remain ZIP archives
whose recognized entries are exactly `users`, `history`, and `goals`.

- Readers accept legacy `age` and `usesKg` fields. Writes use `birthdate` and `mass_unit`, and
  retain `height_cm` or `height_ft` and `height_in` according to `usesCm`.
- Missing optional measurement values retain their established `-1` sentinel. The historical
  active-metabolism-only representation is still normalized to basal metabolism when read.
- Existing keys are retained when current models are written. No schema-version gate or mandatory
  one-time migration was introduced.
- Sanitized fixtures characterize old and current representations. Any future format change must add
  backward-reading tests before changing a writer.

Garmin credentials and tokens are currently stored in the `users` file so existing installations
and backups remain compatible. Keystore encryption requires an explicit migration and recovery
design and remains release-tracked technical debt.

## Automated verification boundary

Local JVM tests cover Android-independent contracts and repository failure injection. The
`androidTest` smoke suite covers resource binding, profile rebinding, editor cancellation, drawer
titles and checked states after recreation, graph preference migration, locale resources, MFA
delivery and cleanup, backup restore, and the merged USB and cleartext manifest policy. GitHub
Actions runs the JVM suite, lint, the minified release build, and test-APK compilation, then
executes the smoke suite serially on Gradle-managed API 27 and API 35 devices.

## Remaining release verification

Automated tests cover persistence compatibility, metric behavior, FIT generation, Garmin
authentication/renewal decisions, and ANT parsing/state transitions. They cannot establish behavior
of external services or hardware. Before release, complete `docs/release-checklist.md`, including
physical ANT measurements, MFA, history download, email sharing, backup restoration, and a complete
background token-renewal cycle.
