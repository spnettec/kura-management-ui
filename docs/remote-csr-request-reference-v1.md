# Retaining an original CSR request

2026-11-17. This is a bounded prospective request-safety change, not a recovery
of earlier lost request IDs or completion of enrollment/release acceptance.

The production remote-management form stores a public reference before its first
CSR RPC: Core request-context UUID, request UUID, gateway identifier and
UNKNOWN/OBSERVED. It verifies the localStorage readback while holding a same-origin
Web Lock. Missing secure-context APIs, storage/locking failures, malformed records
or another outstanding request refuse a new write. No CSR, certificate, private
key, token or authentication decision is stored in this reference.

The original ID remains visible and read-only. Reload, a lost reply or a 15-second
deadline keeps that ID; there is no automatic resend or replacement. Recovery
first reads the current Core context and lists requests only when it matches.
Absent/different contexts preserve UNKNOWN and do not query the old ID on another
Root. Matching context/ID/gateway/public CSR/key hash permits OBSERVED. Explicit
acknowledgment can then clear the public reference; it never removes Core keys,
requests or Root proof. Late callbacks cannot overwrite a later UI state.

The context is an adjacent Core-owned 0600 single-link file under the existing
0700 data parent. Read-only context checks create no files. The first authorized
CSR creates it with CREATE_NEW/NOFOLLOW and syncs the file and directory before
key generation. Existing, partial, linked, unsafe or contradictory files are
preserved and refused. It is a correlation namespace, not Root authorization.
Legacy RPC consumers retain their existing authentication and installation
guards; this change does not establish complete cross-client migration safety.
Browser profile deletion, hard power loss and every other enrollment operation
are outside this bounded durable-reference claim.

The native form uses visible associated labels, native identifier constraints,
format hints, a status live region and text-only DOM writes. Valid submission
disables the generating controls before dispatch. The CSR form uses CSS grid,
48px controls and wrapping public fingerprints. English and Chinese browser
checks include a 390px viewport. Native-v2 installation detection accepts exactly
one protected v1/v2 marker and its executable; it neither starts nor depends on
an agent service and does not weaken Root pairing.

Current Git source was built in fresh detached worktrees with JDK21, keeping the
GWT Java11 compilation target. Selected JVM checks:47 pass,0 failures/errors/skips.
Production-widget/RPC browser fixture:11 cases pass,0 page errors, covering lost
reply/reload, context mismatch/absence, two tabs, storage/locking refusal,
malformed references, timeout/late callback, native validation and Chinese mobile
layout. The browser fixture uses a synthetic authenticated session and is not
native Root acceptance. Initial fixture navigation and fingerprint overflow
failures are retained with the fixes.

In the same native E runtime, code6353614 was freshly packaged and installed once.
Web2 bundle218/DS56 became ACTIVE. A fresh real first login and forced password
change succeeded, with only new password and confirmation visible. One independent
CSR was issued, with original ID7c3361b3-3073-4394-be1c-e18d359525df retained before
the POST. Context43d34f65-3d6c-4f98-af9d-0fd4d6e3e465 and public-key SHA256
52a2f8afb2b29d6742b1af3e456cee46ea4fa5c3608f2252ce7ac58e2f7b6eb2 matched
the real Core files. Reload used scoped reads and did not dispatch another CSR.
Public CSR signature verification passed; the new directories/files are Core
UID996/GID989,0700/0600. Original Core6/local proof7/material proof5/current
material2/native selected6 assets stayed exact. Native Main9001 was not restarted;
Core10205 follows the explicit GWT installation stop/start. Remote remains off.

The password-response observer initially waited for the wrong endpoint and timed
out after the single change; read-only navigation confirmed the successful login.
It was not resubmitted. A read-only WAL check initially assumed a WAL file must
exist; the preserved failed probe was corrected to accept absent or empty WAL,
and native business tables remained zero. Neither observation changed product
admission rules. The reserved C request and earlier UNKNOWN IDs were untouched.

Positive native certificate staging/FD consumption/crypto/channel, full retained
state/cohort/migration and the complete six-component/provider/launcher/install
matrix remain internal pending. All12 parent obligations remain open; only the
original3 external boundaries are deferred. Full public receipts and local-only
fixture secrets stay in the parent workspace evidence directory, not this repo.
