# Data flow

## Read path (feed, chat, friends, profile)

1. UI collects `StateFlow`s from `LocketXViewModel` (the facade in `app/`).
2. On start, the facade `init` hydrates from the Room cache
   (`core/database`, via `LocketXCache`) so the first frame is cache-first,
   then reconciles with the server by stable ID.
3. Feature sync files (`feature/feed/FeedSync`, `feature/chat/ChatSync`,
   `feature/friends/SocialSync`, `feature/profile/ProfileSync`) call the
   API groups in `core/network`, merge deltas into the facade state and
   persist through the cache. Firestore Listen subscriptions are
   account-owned, deduplicated and cancelled on account switch/logout.
4. Push (`integration/push`) routes notifications into the same state;
   it never writes feature state directly.

## Write path (moment upload)

1. Capture/review (`feature/camera`, `feature/capture`) prepares the exact
   upload bytes and a Pending Send snapshot (recipients, group ID,
   self-only, caption overlays).
2. `UploadCoordinator` (`feature/upload`) persists the job in the durable
   journal (`MomentUploadStore`) before leaving review, then drains the
   queue in the foreground; `MomentOutboxJob` (WorkManager) is the
   background safety net. The journal is authoritative: an attempted POST
   is never replayed without server reconciliation, so a moment cannot be
   posted twice.
3. Media transfer (`MomentMediaTransfer`) streams bytes to storage, then
   the coordinator posts the moment through `core/network` and waits for
   the server acknowledgement before marking the preview confirmed and
   refreshing the feed.
4. Account isolation: every job, listener and request is owned by the
   account that created it and is cancelled or ignored after a switch.

## Caption data

Shared caption overlay/upload models, validation and serialization live in
`core/model` (so `core/network` and the moment model do not depend on a
feature); picker, artwork and rendering live in `feature/caption`.
The JSON wire format is unchanged by the refactor; the same renderer draws
captions in the app and in the widget (`integration/widget`), sharing the
existing bitmap cache budget.

## Session

`core/storage/SessionManager` owns tokens and account-scoped preferences.
Token refresh is single-flight in `core/network`; account switching drains
owned work (`stopForAccountChange`) before credentials change.
