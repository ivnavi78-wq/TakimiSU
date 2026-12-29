# Known issues

Problems found in Komikku's code that are known but not fixed yet, usually because they are rare, minor or need a bigger change than the work that found them. Each entry says where the problem is, how to hit it, what a fix looks like, and whether upstream (mihon / TachiyomiSY) has fixed it.

When you fix an entry, delete it in the same commit. When you find a problem you won't fix now, add it here instead of leaving it in a review or a commit message. Keep each entry self-contained: name files and functions rather than line numbers, which go stale. Entries are grouped by area (downloads, WebView, Cloudflare): add a new one next to the entries it relates to, the same file or class first, and only at the end when it relates to none.

Severity: **race** = only under a thread-timing window, **minor** = small user impact, **leak** = resources kept longer than needed, **convention** = breaks a rule in `AGENTS.md` without a user-visible bug.

---

## Sync

### Older clients can publish an outdated chapter bookmark

In `SyncMergePolicy.mergeChapter`, a pre-226 client ignores the independent bookmark revision. Start with a shared bookmark, remove it on the new device without turning a page and sync through an older device. The old writer may publish the bookmark again at equal reading progress. The new device retains its explicit removal. Update both writers to preserve independent edits. The pinned Komikku and TachiyomiSY clients also use a shared chapter version. See [paired reproduction and limits](audit/acceptance-226.md).

### Renaming or deleting a whole category can restore its old name from a peer

In `SyncMergePolicy.mergeCategories`, create category A with a title, sync it, then rename A to B on one device. The other writer can bring back A alongside B. Deleting the whole category also removes its membership revisions via the foreign key. A peer that kept A can publish it again. Explicitly removing individual memberships is handled separately. Category row IDs are local and can coincide on independent installations. A portable category identity and explicit definition changes must be tested before propagating a whole-category deletion. The pinned Komikku and TachiyomiSY versions also map categories by name. See [reproduction](audit/acceptance-228.md).

### Some WebDAV providers acknowledge overlapping writes to the same revision

**Race.** In `WebDavSyncService.doSync`, two clients may read the same revision and each receive a success from a provider that fails to enforce preconditions atomically. One snapshot can overwrite the other. Reproduced on disposable rclone and Apache configurations, with a serialized Apache control. Require atomic server preconditions for concurrent writers. A client-side readback alone cannot guarantee them. Upstream resolution is unverified. See [server configurations and results](audit/acceptance-226.md).
