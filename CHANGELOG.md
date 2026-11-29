# Changelog

## 3.28 (2026-11-29)

- Garmin history downloads merge into current history and preserve local edits made during the
  download. Reads wait for backup restore or rollback to finish.
- User and goal editors keep drafts separate from saved records. Stale edits are rejected, and
  delayed Garmin renewals leave newer connections intact.
- Profile age is derived from birthdate, and metric and imperial heights share a single internal
  value. Existing profile and backup formats remain compatible.
- Cancelling Garmin verification closes the prompt. Credential sign-in starts a fresh HTTP
  session. ANT save failures are delivered when the weight screen reattaches.
- Search preserves the selected profile even when names match. Goal choices come from the metric
  registry, graph preferences persist stable names, and the weight screen uses the profile index
  to find trend comparisons.
- Screen titles survive Activity recreation. Android smoke tests cover drawer navigation, graph
  preference migration, locale resources, and backup restore.

## 3.27 (2026-08-16)

Changes since 3.26:

- Added CSV history export and improved FIT generation verification.
- Added an ANT scale-information view for manufacturer, model, hardware/software revision, serial
  number, operating time, voltage, and battery status when the scale broadcasts those fields.
- Migrated Garmin authentication to DI OAuth2 and strengthened token renewal, MFA notification,
  security-provider recovery, cookie isolation, foreground-operation, and history-import behavior.
- Made multi-file data changes atomic and hardened backup/restore, repository write failures,
  selected-profile handling, history expansion, editor state, and process recreation.
- Fixed muscle-only segment display, unavailable goal progress, USB device eligibility, and several
  accessibility labels.
- Enlarged and vertically centered the Garmin Connect and email indicators in user rows.
- Expanded local and Android smoke-test coverage and added continuous integration checks.

The persisted `users`, `history`, and `goals` formats remain compatible with earlier releases.
