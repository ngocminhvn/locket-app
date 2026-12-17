# SignatureKiller (ApkSignatureKillerEx port)

This directory vendors the `sigkiller.py` port of
[ApkSignatureKillerEx](https://github.com/L-JINBIN/ApkSignatureKillerEx) by
L-JINBIN, together with `apktool.jar` (Apache License 2.0) and the LSPosed
`hiddenapibypass` smali helper.

It injects `KillerApplication`, which replaces `PackageInfo.CREATOR` so
`PackageManager` reports the original LocketX certificate. This is what lets the
`locket-4252a` Firebase project accept FIS/FCM requests from a locally signed
build. If an origin APK is supplied, it is embedded at
`assets/SignatureKiller/origin.apk` and the native hook redirects APK file reads
to it as well.

**Only use this on APKs you own or are authorized to test.**

`origin-cert.pem` is the public signing certificate of the official LocketX
1.247.2 APK (SHA-1 `187A27D3D7364A044307F56E66230F973DCCD5B7`). It contains no
private key.

## Usage

CI passes the repository keystore explicitly:

```bash
python3 scripts/sigkiller/sigkiller.py app-release.apk \
  --cert scripts/sigkiller/origin-cert.pem \
  --package com.locket.app \
  --fis-package com.locket.Locket \
  --apktool scripts/sigkiller/apktool.jar \
  --zipalign "$ANDROID_HOME/build-tools/36.0.0/zipalign" \
  --apksigner "$ANDROID_HOME/build-tools/36.0.0/apksigner" \
  --keystore "$KEYSTORE" --alias androiddebugkey \
  --ks-pass android --key-pass android \
  -o output/LocketX-goldpush.apk
```

Pass `--origin <original.apk>` only if you have the original signed APK and want
the native hook to serve it. Without it, the target APK is embedded and only the
Java certificate is spoofed, which is enough for Firebase Installations.

### Changing the applicationId

`--package` is the **real installed package** whose `PackageInfo` is spoofed; it
must match the APK's `applicationId`. `--fis-package` is separate: it rewrites
the `X-Android-Package` header that Firebase Installations sends. Use it when
the APK is built with an applicationId other than `com.locket.Locket` (the
repository default is `com.locket.app`) but must still use the original
`locket-4252a` project:

```bash
python3 scripts/sigkiller/sigkiller.py app-release.apk \
  --cert scripts/sigkiller/origin-cert.pem \
  --package com.locket.app \
  --fis-package com.locket.Locket \
  ...
```

Without `--fis-package`, FIS sends the installed package name and the original
project returns 403 even with the correct certificate. The patch is a narrow
smali rewrite of the `X-Android-Package` header; the certificate header still
comes from the real (spoofed) `PackageInfo`. If the Firebase SDK layout changes,
the script fails instead of silently shipping a build that cannot register.
