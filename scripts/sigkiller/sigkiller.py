#!/usr/bin/env python3
"""
sigkiller.py - port ApkSignatureKillerEx ("MT 去签") to an APK.

What it does
------------
1. Decodes the target APK with apktool.
2. Injects the KillerApplication smali classes (from ApkSignatureKillerEx).
3. Makes the target Application class inherit from KillerApplication, so the
   static initializer runs before the app starts.
4. Embeds the *original signed* APK at assets/SignatureKiller/origin.apk.
5. Adds libSignatureKiller.so for the 4 Android ABIs.
6. Rebuilds, zipaligns and signs the result.

How the trick works
-------------------
* Java layer: replaces PackageInfo.CREATOR so PackageInfo returned from
  PackageManager already contains the original certificate.
* Native layer: hooks open/open64/openat/openat64 and redirects reads of the
  installed base.apk to the embedded original APK, so code that reads the APK
  file directly also sees the original signature.

Only use this on APKs you own or are authorized to test.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import os
import re
import shutil
import ssl
import struct
import subprocess
import sys
import tempfile
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
TEMPLATE = HERE / "template"
KILLER_CLASS = "bin.mt.signature.KillerApplication"
KILLER_PROVIDER = "bin.mt.signature.KillerProvider"
KILLER_SMALI = "Lbin/mt/signature/KillerApplication;"
ANDROID_APP = "Landroid/app/Application;"
ORIGIN_ASSET = Path("assets/SignatureKiller/origin.apk")


# ---------------------------------------------------------------------------
# helpers
# ---------------------------------------------------------------------------

def die(msg: str) -> None:
    print(f"error: {msg}", file=sys.stderr)
    raise SystemExit(1)


def run(cmd, cwd=None, capture=False):
    cmd = [str(x) for x in cmd]
    print("+", " ".join(cmd), flush=True)
    if capture:
        return subprocess.run(cmd, cwd=cwd, text=True,
                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    return subprocess.run(cmd, cwd=cwd, check=True)


def find_java() -> str:
    java = shutil.which("java")
    if not java:
        die("java not found in PATH")
    return java


def find_apktool(explicit: str | None) -> list[str]:
    if explicit:
        p = Path(explicit)
        if not p.exists():
            die(f"apktool not found: {p}")
    elif (HERE / "apktool.jar").exists():
        p = HERE / "apktool.jar"
    elif os.environ.get("APKTOOL_JAR"):
        p = Path(os.environ["APKTOOL_JAR"])
    elif shutil.which("apktool"):
        return ["apktool"]
    else:
        die("apktool not found; put apktool.jar next to this script or pass --apktool")
    if p.suffix.lower() == ".jar":
        return [find_java(), "-Xmx6g", "-jar", str(p)]
    return [str(p)]


def _version_key(path: Path):
    return [int(x) if x.isdigit() else x for x in re.split(r"[.-]", path.name)]


def find_build_tool(name: str, explicit: str | None = None) -> str:
    if explicit:
        if not Path(explicit).exists():
            die(f"{name} not found: {explicit}")
        return explicit
    candidates: list[Path] = []
    for env in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        root = os.environ.get(env)
        if root:
            candidates.append(Path(root) / "build-tools")
    candidates += [
        Path.home() / "Android/Sdk/build-tools",
        Path("/opt/android-sdk/build-tools"),
        Path("/usr/lib/android-sdk/build-tools"),
    ]
    found: list[Path] = []
    for base in candidates:
        if base.is_dir():
            for d in base.iterdir():
                if d.is_dir() and (d / name).exists():
                    found.append(d / name)
    if found:
        found.sort(key=_version_key)
        return str(found[-1])
    which = shutil.which(name)
    if which:
        return which
    die(f"{name} not found; install Android build-tools or pass --{name}")


def smali_dirs(decoded: Path) -> list[Path]:
    dirs = []
    for p in decoded.iterdir():
        if p.is_dir() and (p.name == "smali" or re.fullmatch(r"smali_classes\d+", p.name)):
            dirs.append(p)
    dirs.sort(key=lambda p: 1 if p.name == "smali" else int(p.name.rsplit("classes", 1)[1]))
    return dirs


def find_class_file(decoded: Path, class_name: str) -> Path | None:
    rel = class_name.replace(".", "/") + ".smali"
    for d in smali_dirs(decoded):
        p = d / rel
        if p.exists():
            return p
    return None


def read_text(path: Path) -> str:
    return path.read_text(encoding="utf-8", errors="surrogateescape")


def write_text(path: Path, text: str) -> None:
    path.write_text(text, encoding="utf-8", errors="surrogateescape")


def smali_escape(s: str) -> str:
    return s.replace("\\", "\\\\").replace('"', '\\"')


# ---------------------------------------------------------------------------
# APK certificate extraction
# ---------------------------------------------------------------------------

def _read_u32(buf: bytes, off: int) -> tuple[int, int]:
    return struct.unpack_from("<I", buf, off)[0], off + 4


def _certs_from_signing_block(buf: bytes, cd_off: int) -> tuple[list[bytes], int | None]:
    if cd_off < 24 or buf[cd_off - 16:cd_off] != b"APK Sig Block 42":
        return [], None
    size = struct.unpack_from("<Q", buf, cd_off - 24)[0]
    start = cd_off - size - 8
    if start < 0 or struct.unpack_from("<Q", buf, start)[0] != size:
        return [], None
    off = start + 8
    pairs: list[tuple[int, bytes]] = []
    while off < cd_off - 24:
        ln = struct.unpack_from("<Q", buf, off)[0]
        off += 8
        end = off + ln
        if end > cd_off - 24 or ln < 4:
            return [], None
        pid = struct.unpack_from("<I", buf, off)[0]
        pairs.append((pid, buf[off + 4:end]))
        off = end

    # Prefer v3.1/v3 (key rotation aware), then v2.
    for pid in (0xF05368C0, 0x7109871A):
        for pair_id, val in pairs:
            if pair_id != pid:
                continue
            try:
                o = 0
                signers_len, o = _read_u32(val, o)
                signers_end = o + signers_len
                if signers_end > len(val):
                    continue
                signer_len, o = _read_u32(val, o)
                signer_end = o + signer_len
                if signer_end > signers_end:
                    continue
                signed_len, o = _read_u32(val, o)
                signed = val[o:o + signed_len]
                so = 0
                digest_len, so = _read_u32(signed, so)
                so += digest_len
                certs_len, so = _read_u32(signed, so)
                co, cend = so, so + certs_len
                certs: list[bytes] = []
                while co < cend:
                    clen, co = _read_u32(signed, co)
                    certs.append(signed[co:co + clen])
                    co += clen
                if certs:
                    return certs, pid
            except (struct.error, IndexError):
                continue
    return [], None


def _certs_from_v1(apk: Path) -> list[bytes]:
    openssl = shutil.which("openssl")
    if not openssl:
        return []
    try:
        with zipfile.ZipFile(apk) as zf:
            names = [n for n in zf.namelist()
                     if n.startswith("META-INF/") and n.upper().endswith((".RSA", ".DSA", ".EC"))]
            if not names:
                return []
            name = names[0]
            with tempfile.TemporaryDirectory() as td:
                src = Path(td) / "sig.bin"
                dst = Path(td) / "cert.pem"
                src.write_bytes(zf.read(name))
                r = subprocess.run([openssl, "pkcs7", "-inform", "DER", "-in", str(src),
                                    "-print_certs", "-out", str(dst)],
                                   stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
                if r.returncode != 0 or not dst.exists():
                    return []
                pem = dst.read_text(errors="ignore")
                m = re.search(r"-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----", pem, re.S)
                if not m:
                    return []
                return [ssl.PEM_cert_to_DER_cert(m.group(0))]
    except Exception:
        return []


def extract_cert_der(apk: Path) -> tuple[bytes, str]:
    """Return (DER cert, scheme description) of the first signer."""
    data = apk.read_bytes()
    try:
        with zipfile.ZipFile(apk) as zf:
            cd_off = zf.start_dir
    except Exception:
        cd_off = -1
    if cd_off > 0:
        certs, pid = _certs_from_signing_block(data, cd_off)
        if certs:
            return certs[0], f"APK Signature Scheme v2/v3 (block 0x{pid:08x})"
    certs = _certs_from_v1(apk)
    if certs:
        return certs[0], "JAR/v1 signature"
    die(f"could not extract a signing certificate from {apk}")


# ---------------------------------------------------------------------------
# smali / manifest patching
# ---------------------------------------------------------------------------

def patch_killer_smali(path: Path, package: str, cert_b64: str) -> None:
    text = read_text(path)
    start = text.find(".method static constructor <clinit>()V")
    if start < 0:
        die(f"unexpected template: no <clinit> in {path}")
    end = text.find(".end method", start)
    block = text[start:end]

    block, n1 = re.subn(r'const-string v0, "(?:[^"\\]|\\.)*"',
                        'const-string v0, "' + smali_escape(package) + '"', block, count=1)
    block, n2 = re.subn(r'const-string v1, "(?:[^"\\]|\\.)*"',
                        'const-string v1, "' + smali_escape(cert_b64) + '"', block, count=1)
    if n1 != 1 or n2 != 1:
        die(f"could not patch package/cert strings in {path}")
    write_text(path, text[:start] + block + text[end:])


def patch_fis_package(decoded: Path, fis_package: str) -> int:
    """Rewrite Firebase Installations' X-Android-Package header.

    FIS builds its request headers from ``Context.getPackageName()``. When the
    APK is installed under a different applicationId, the original Firebase
    project rejects the request (403). This replaces just that header value
    with a fixed package while leaving the certificate header untouched, so
    SignatureKiller's PackageInfo spoof still supplies the original cert.

    The match is deliberately narrow: a ``const-string ... "X-Android-Package"``
    followed by ``Context.getPackageName()`` whose result feeds
    ``URLConnection.addRequestProperty``. The same class also calls
    ``getPackageName()`` for the certificate fingerprint and log messages;
    those must keep using the real installed package.
    """
    header_re = re.compile(r'^(\s*)const-string\s+[vp]\d+,\s*"X-Android-Package"\s*$')
    invoke_re = re.compile(
        r'^\s*invoke-virtual \{[vp]\d+\}, '
        r'Landroid/content/Context;->getPackageName\(\)Ljava/lang/String;\s*$')
    move_re = re.compile(r'^\s*move-result-object\s+([vp]\d+)\s*$')
    add_re = re.compile(
        r'^\s*invoke-virtual \{([^}]*)\}, '
        r'Ljava/net/URLConnection;->addRequestProperty\(Ljava/lang/String;Ljava/lang/String;\)V\s*$')

    total = 0
    for smali_dir in smali_dirs(decoded):
        for path in smali_dir.rglob("*.smali"):
            text = read_text(path)
            if '"X-Android-Package"' not in text:
                continue
            lines = text.splitlines(keepends=True)
            changed = False
            i = 0
            while i < len(lines):
                if not header_re.match(lines[i]):
                    i += 1
                    continue

                # Find the getPackageName() call that builds this header.
                invoke_idx = None
                for j in range(i + 1, min(len(lines), i + 40)):
                    if invoke_re.match(lines[j]):
                        invoke_idx = j
                        break
                    if lines[j].lstrip().startswith(".method"):
                        break
                if invoke_idx is None:
                    i += 1
                    continue

                # move-result-object must be the next instruction.
                k = invoke_idx + 1
                while k < len(lines) and (not lines[k].strip() or
                                          lines[k].lstrip().startswith(".line")):
                    k += 1
                move_m = move_re.match(lines[k]) if k < len(lines) else None
                if not move_m:
                    i += 1
                    continue
                result_reg = move_m.group(1)

                # The result must be used by addRequestProperty, not e.g. a log.
                feeds_header = False
                for m in range(k + 1, min(len(lines), k + 8)):
                    add_m = add_re.match(lines[m])
                    if add_m:
                        feeds_header = result_reg in {
                            reg.strip() for reg in add_m.group(1).split(",")}
                        break
                    if lines[m].lstrip().startswith(".method"):
                        break
                if not feeds_header:
                    i += 1
                    continue

                indent = lines[invoke_idx][:len(lines[invoke_idx]) -
                                           len(lines[invoke_idx].lstrip())]
                lines[invoke_idx] = (
                    f'{indent}const-string {result_reg}, '
                    f'"{smali_escape(fis_package)}"\n')
                del lines[k]
                changed = True
                total += 1
                i = invoke_idx + 1

            if changed:
                write_text(path, "".join(lines))
                print(f"FIS: patched {path.relative_to(decoded)}")
    return total


def manifest_info(manifest: Path) -> tuple[str, str, str | None]:
    text = read_text(manifest)
    pkg_m = re.search(r'<manifest\b[^>]*\bpackage="([^"]+)"', text)
    if not pkg_m:
        die("cannot find package= in AndroidManifest.xml")
    app_m = re.search(r"<application\b[^>]*>", text)
    if not app_m:
        die("cannot find <application> in AndroidManifest.xml")
    tag = app_m.group(0)
    name_m = re.search(r'\bandroid:name="([^"]*)"', tag)
    return text, pkg_m.group(1), (name_m.group(1) if name_m else None)


def set_manifest_app_name(manifest: Path, name: str) -> None:
    text, _, current = manifest_info(manifest)
    app_m = re.search(r"<application\b[^>]*>", text)
    assert app_m
    tag = app_m.group(0)
    if current is not None:
        new_tag = re.sub(r'\bandroid:name="[^"]*"', f'android:name="{name}"', tag, count=1)
    else:
        new_tag = tag[:-1].rstrip() + f' android:name="{name}">'
    write_text(manifest, text[:app_m.start()] + new_tag + text[app_m.end():])


def add_killer_provider(decoded: Path, package: str) -> None:
    """Register the ContentProvider that triggers KillerApplication.<clinit>.

    Subclassing the app's Application class adds a method reference to
    classes.dex. When that dex is already at the 65536 method-id limit (common
    for large release builds), smali can no longer assemble it. Content
    providers are created before Application.onCreate, so they are an equally
    early hook that only lives in the injected classesN.dex.
    """
    manifest = decoded / "AndroidManifest.xml"
    text = read_text(manifest)
    if KILLER_PROVIDER in text:
        return
    app_m = re.search(r"<application\b[^>]*>", text)
    if not app_m:
        die("cannot find <application> in AndroidManifest.xml")
    authority = f"{package}.sigkiller"
    tag = (
        f'\n        <provider\n'
        f'            android:name="{KILLER_PROVIDER}"\n'
        f'            android:authorities="{authority}"\n'
        f'            android:exported="false"\n'
        f'            android:initOrder="2147483647" />'
    )
    write_text(manifest, text[:app_m.end()] + tag + text[app_m.end():])


def normalize_class_name(name: str, package: str) -> str:
    if name.startswith("."):
        return package + name
    if "." not in name:
        return package + "." + name
    return name


def patch_application_class(decoded: Path, app_name: str, package: str) -> tuple[Path, str]:
    cls = normalize_class_name(app_name, package)
    for _ in range(32):
        path = find_class_file(decoded, cls)
        if not path:
            die(f"application class {cls} not found in smali")
        text = read_text(path)
        m = re.search(r"^\.super L([^;]+);", text, re.M)
        if not m:
            die(f"no .super in {path}")
        super_cls = m.group(1).replace("/", ".")
        if super_cls == KILLER_CLASS:
            return path, cls
        if super_cls == "android.app.Application":
            old_super = "L" + m.group(1) + ";"
            text = text.replace(".super " + old_super, ".super " + KILLER_SMALI, 1)
            old_init = f"invoke-direct {{p0}}, {old_super}-><init>()V"
            new_init = f"invoke-direct {{p0}}, {KILLER_SMALI}-><init>()V"
            if old_init not in text:
                die(f"{path}: no no-arg Application constructor call ({old_init!r})")
            text = text.replace(old_init, new_init)
            write_text(path, text)
            return path, cls
        if super_cls.startswith(("android.", "java.")):
            die(f"{cls} extends {super_cls}; cannot safely insert KillerApplication")
        cls = super_cls
    die("application superclass chain is too deep")


def copy_template_smali(decoded: Path, force: bool) -> Path:
    existing = find_class_file(decoded, KILLER_CLASS)
    if existing and not force:
        die(f"{KILLER_CLASS} already exists at {existing}; use --force to overwrite")
    dirs = smali_dirs(decoded)
    nums = [1 if d.name == "smali" else int(d.name.rsplit("classes", 1)[1]) for d in dirs]
    nxt = max(nums) + 1 if nums else 1
    dest = decoded / ("smali" if nxt == 1 else f"smali_classes{nxt}")
    (dest / "bin/mt/signature").mkdir(parents=True, exist_ok=True)
    (dest / "org/lsposed/hiddenapibypass").mkdir(parents=True, exist_ok=True)
    for src in (TEMPLATE / "smali").rglob("*.smali"):
        rel = src.relative_to(TEMPLATE / "smali")
        target = dest / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, target)
    return dest


def inject_native_libs(decoded: Path) -> None:
    for src in (TEMPLATE / "lib").glob("*/libSignatureKiller.so"):
        abi = src.parent.name
        dst = decoded / "lib" / abi / "libSignatureKiller.so"
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, dst)


def inject_origin(decoded: Path, origin: Path) -> None:
    dst = decoded / ORIGIN_ASSET
    dst.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy2(origin, dst)


# ---------------------------------------------------------------------------
# main
# ---------------------------------------------------------------------------

def main() -> int:
    ap = argparse.ArgumentParser(
        description="Inject ApkSignatureKillerEx into an APK (MT-style signature bypass).")
    ap.add_argument("target", help="APK to patch")
    ap.add_argument("--origin", help="signed APK whose signature should be spoofed (default: target)")
    ap.add_argument("--cert", help="certificate as base64 DER/PEM, or a PEM/DER file (default: from --origin)")
    ap.add_argument("--package", help="package name to fake (default: target package)")
    ap.add_argument("--fis-package",
                    help="fixed package for Firebase Installations' X-Android-Package "
                         "header (default: leave Context.getPackageName())")
    ap.add_argument("-o", "--out", help="output APK (default: <target>-sigkilled.apk)")
    ap.add_argument("--apktool", help="apktool.jar or apktool executable")
    ap.add_argument("--zipalign", help="zipalign path")
    ap.add_argument("--apksigner", help="apksigner path")
    ap.add_argument("--keystore", help="signing keystore (default: bundled debug.keystore)")
    ap.add_argument("--alias", default="androiddebugkey")
    ap.add_argument("--ks-pass", default="android")
    ap.add_argument("--key-pass", default="android")
    ap.add_argument("--workdir", help="keep decoded files here")
    ap.add_argument("--force", action="store_true", help="overwrite existing KillerApplication classes")
    ap.add_argument("--no-sign", action="store_true", help="stop after zipalign")
    args = ap.parse_args()

    target = Path(args.target).expanduser().resolve()
    if not target.exists():
        die(f"target not found: {target}")
    origin = Path(args.origin).expanduser().resolve() if args.origin else target
    if not origin.exists():
        die(f"origin not found: {origin}")

    out = Path(args.out).expanduser().resolve() if args.out else \
        target.with_name(target.stem + "-sigkilled.apk")
    out.parent.mkdir(parents=True, exist_ok=True)

    # certificate to spoof
    if args.cert:
        raw = Path(args.cert).expanduser()
        if raw.exists():
            data = raw.read_bytes()
            if b"BEGIN CERTIFICATE" in data:
                m = re.search(rb"-----BEGIN CERTIFICATE-----.*?-----END CERTIFICATE-----", data, re.S)
                if not m:
                    die("no PEM certificate found")
                der = ssl.PEM_cert_to_DER_cert(m.group(0).decode())
            else:
                der = data
        else:
            der = base64.b64decode(re.sub(r"\s+", "", args.cert))
        scheme = "user supplied --cert"
    else:
        der, scheme = extract_cert_der(origin)

    cert_b64 = base64.b64encode(der).decode()
    cert_sha1 = hashlib.sha1(der).hexdigest().upper()
    cert_sha256 = hashlib.sha256(der).hexdigest().upper()

    # read target package
    work_root = None
    cleanup = False
    if args.workdir:
        work_root = Path(args.workdir).expanduser().resolve()
        work_root.mkdir(parents=True, exist_ok=True)
    else:
        work_root = Path(tempfile.mkdtemp(prefix="sigkiller-"))
        cleanup = True

    decoded = work_root / "decoded"
    try:
        apktool = find_apktool(args.apktool)
        zipalign = find_build_tool("zipalign", args.zipalign)
        apksigner = find_build_tool("apksigner", args.apksigner)

        run(apktool + ["d", "-f", "-o", decoded, target])

        package = args.package
        if not package:
            _, package, _ = manifest_info(decoded / "AndroidManifest.xml")

        # 1) inject KillerApplication smali
        smali_out = copy_template_smali(decoded, args.force)
        killer = smali_out / "bin/mt/signature/KillerApplication.smali"
        patch_killer_smali(killer, package, cert_b64)

        # 2) run the killer from a provider so classes.dex stays untouched
        add_killer_provider(decoded, package)
        print(f"manifest: added {KILLER_PROVIDER} content provider")

        # 3) optional FIS package-header override for non-original applicationIds
        if args.fis_package:
            n = patch_fis_package(decoded, args.fis_package)
            if n == 0:
                die("--fis-package was requested but no FIS X-Android-Package "
                    "header was found; the Firebase SDK layout may have changed")
            print(f"FIS: rewrote {n} X-Android-Package header(s) to {args.fis_package}")

        # 4) native libs + original signed APK
        inject_native_libs(decoded)
        inject_origin(decoded, origin)

        # 4) rebuild
        unsigned = work_root / "unsigned.apk"
        aligned = work_root / "aligned.apk"
        run(apktool + ["b", decoded, "-o", unsigned])

        run([zipalign, "-p", "-f", "4", unsigned, aligned])

        if args.no_sign:
            shutil.copy2(aligned, out)
        else:
            keystore = Path(args.keystore).expanduser() if args.keystore else (HERE / "debug.keystore")
            if not keystore.exists():
                keystore = Path.home() / ".android/debug.keystore"
            if not keystore.exists():
                die("no keystore found; pass --keystore or create ~/.android/debug.keystore")
            run([apksigner, "sign",
                 "--ks", keystore,
                 "--ks-key-alias", args.alias,
                 "--ks-pass", f"pass:{args.ks_pass}",
                 "--key-pass", f"pass:{args.key_pass}",
                 "--v1-signing-enabled", "true",
                 "--v2-signing-enabled", "true",
                 "--v3-signing-enabled", "true",
                 "--v4-signing-enabled", "false",
                 "--out", out, aligned])

        print()
        print("=" * 68)
        print(f"output          : {out}")
        print(f"size            : {out.stat().st_size / 1024 / 1024:.1f} MiB")
        print(f"package         : {package}")
        print(f"origin apk      : {origin}")
        print(f"origin scheme   : {scheme}")
        print(f"spoofed cert SHA1   : {cert_sha1}")
        print(f"spoofed cert SHA256 : {cert_sha256}")
        print("=" * 68)
        if not args.no_sign:
            r = run([apksigner, "verify", "--print-certs", out], capture=True)
            if r.returncode != 0:
                print(r.stdout)
                die("apksigner verify failed")
            for line in r.stdout.splitlines():
                if line.startswith(("Verifies", "Verified using", "Signer #1 certificate")):
                    print(line)
        print("\nInstall with:")
        print(f"  adb install -r {out}")
        return 0
    finally:
        if cleanup:
            shutil.rmtree(work_root, ignore_errors=True)


if __name__ == "__main__":
    raise SystemExit(main())
