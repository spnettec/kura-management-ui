# Key workflow browser fixtures

This runs the production `GatewayKeyGenerationUi`, native controls and file download/upload through actual HTTPS and GWT RPC serialization. The server uses the production generation/handoff codecs, servlet methods and sender journals. Root replies, key/backup bytes and the human session are synthetic. It does not establish installed Main, human ADMIN/XSRF, Root/systemd or cryptographic acceptance, and it never contacts a retained gateway.

After the normal workspace dependencies and console frontend Playwright are available, run from current Git source:

```sh
python3 bundles/org.eclipse.kura.web2.test/src/browser/run_generation_browser.py \
  --java-home /Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
  --maven-repo /Users/heyoulin/.m2/repository
```

The runner uses Maven offline, the existing browser, JDK 21 or newer and a test-only loopback certificate. It compiles the widget in English/Chinese, starts its own JVM fixture, then removes only its own temporary session data and stops that JVM. Outputs are reusable under the test module's `target/generation-ui-browser`; no old evidence or private workspace metadata is required. `--playwright-package` can point to another existing Playwright package.json. The synthetic TLS password is not a product credential.

The browser checks native form validation and focus, preparation/download/reordered upload/verification/plan/explicit consent/issuance, in-memory credential clearing, incorrect uploads, lost/missing original replies across reload, storage failure, tab coordination and mobile Chinese labels. No publication or startup request is sent.

## Original reservation metadata

`run_admission_browser.py` builds and tests the production `GatewayKeyAdmissionUi` independently of the old generation scenario:

```sh
python3 bundles/org.eclipse.kura.web2.test/src/browser/run_admission_browser.py \
  --java-home /Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
  --maven-repo /Users/heyoulin/.m2/repository
```

It covers all three GWT sender kinds, original metadata reads, explicit close and immutable NoDispatch, lost close replies, private key intents, unknown/mismatched replies, native dialog keyboard/cancel behavior and Chinese mobile layout. `--skip-unit` reuses an already completed current-source JVM test run. Root authority and the human session are explicit models; the fixture creates only synthetic admission metadata and never invokes a key writer. This is separate from installed Main, real ADMIN/XSRF or native key acceptance. Outputs under `target/admission-ui-browser` may be deleted after the run stops.

## Retained history archives

`run_archive_browser.py` builds the production `GatewayKeyArchiveUi` and exercises the production archive RPC and private journals:

```sh
python3 bundles/org.eclipse.kura.web2.test/src/browser/run_archive_browser.py \
  --java-home /Library/Java/JavaVirtualMachines/temurin-21.jdk/Contents/Home \
  --maven-repo /Users/heyoulin/.m2/repository
```

The cases cover all five physical history types, ordinary and standalone NoDispatch receipts, 20-record pagination, owned original metadata, reload, stale proofs, missing original replies, explicit same-ID metadata continuation, HTTP reply loss, offline Root, delayed callbacks, native dialog keyboard/cancel behavior and Chinese mobile layout. No archive send happens on selection or preview. Native key writers are forbidden; all original synthetic journal bytes remain in place. Root/systemd and the human session are explicit models, so this does not establish installed Main or real administrator-session acceptance. `--skip-unit` requires an already completed current-source JVM test run. Once the owned JVM stops, `target/archive-ui-browser` can be deleted and rebuilt without old evidence or credentials.

## Original remote CSR requests

Build and install `org.eclipse.kura.management.local` and `org.eclipse.kura.web2` from the same checkout into the same Maven cache first. The runner compares both production source trees, packaged JARs and the browser fixture classpath. Run from the management UI repository with a fresh work directory.

```sh
KURA_BROWSER_CHANNEL=chrome python3 bundles/org.eclipse.kura.web2.test/src/browser/run_csr_browser.py \
  --java-home "$JAVA_HOME" \
  --maven-repo "$HOME/.m2/repository" \
  --production-tree "$PWD" \
  --work "$PWD/target/csr-browser-$(date +%Y%m%d%H%M%S)" \
  --playwright-package "$PWD/../kura-management-console/frontend/react/package.json"
```

Use JDK 21, Maven 3 and a populated offline repository. `--production-tree` also accepts a fresh build of the identical sources in a separate directory. The fixture exercises the production GWT widget over loopback HTTPS with synthetic identity responses. It covers storage failure, original request recovery, conflicting tabs, timeout and a Chinese mobile view. Keep the test TLS key and synthetic state local. The retained gateway is never contacted by this command.
