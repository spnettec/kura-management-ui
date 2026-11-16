# Generation UI browser fixture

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
