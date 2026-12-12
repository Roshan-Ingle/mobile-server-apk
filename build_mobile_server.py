#!/usr/bin/env python3
import argparse
import os
import re
import subprocess
import tempfile
import zipfile
from pathlib import Path
from PIL import Image, ImageDraw


def run(cmd, cwd=None):
    print(f"+ {' '.join(str(c) for c in cmd)}", flush=True)
    subprocess.run(cmd, cwd=cwd, check=True)


def find_sdk():
    sdk_root = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT") or "/usr/local/lib/android/sdk")
    platforms = sorted(
        (sdk_root / "platforms").glob("android-*"),
        key=lambda p: int(re.sub(r"\D", "", p.name) or 0),
        reverse=True,
    )
    platform_dir = platforms[0]
    target_sdk = int(re.sub(r"\D", "", platform_dir.name))
    android_jar = platform_dir / "android.jar"

    build_tools_dirs = sorted(
        (sdk_root / "build-tools").iterdir(),
        key=lambda p: [int(x) if x.isdigit() else 0 for x in re.split(r"[.-]", p.name)],
        reverse=True,
    )
    build_tools = build_tools_dirs[0]
    print(f"Using platform={platform_dir.name} (API {target_sdk}), build-tools={build_tools.name}", flush=True)
    return android_jar, build_tools, target_sdk


def generate_minimalist_icon(res_dir: Path):
    # Minimalist pitch-black server stack icon with green live indicator dot
    img = Image.new("RGBA", (512, 512), (0, 0, 0, 255))
    d = ImageDraw.Draw(img)
    # Two clean server rack bars
    d.rounded_rectangle((108, 148, 404, 232), radius=24, fill=(18, 18, 18, 255), outline=(245, 245, 245, 255), width=10)
    d.rounded_rectangle((108, 280, 404, 364), radius=24, fill=(18, 18, 18, 255), outline=(245, 245, 245, 255), width=10)
    # Green live LEDs + crisp white status lines
    d.ellipse((146, 176, 174, 204), fill=(34, 197, 94, 255))
    d.rounded_rectangle((204, 184, 362, 196), radius=6, fill=(160, 160, 160, 255))
    d.ellipse((146, 308, 174, 336), fill=(34, 197, 94, 255))
    d.rounded_rectangle((204, 316, 332, 328), radius=6, fill=(160, 160, 160, 255))

    densities = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
    for density, size in densities.items():
        d_dir = res_dir / f"mipmap-{density}"
        d_dir.mkdir(parents=True, exist_ok=True)
        resized = img.resize((size, size), Image.Resampling.LANCZOS)
        resized.save(d_dir / "ic_launcher.png", format="PNG", optimize=True)
        resized.save(d_dir / "ic_launcher_round.png", format="PNG", optimize=True)

    fg_canvas = Image.new("RGBA", (432, 432), (0, 0, 0, 0))
    inner = img.resize((288, 288), Image.Resampling.LANCZOS)
    fg_canvas.paste(inner, (72, 72), inner)
    fg_canvas.save(res_dir / "mipmap-xxxhdpi" / "ic_launcher_foreground.png", format="PNG", optimize=True)

    anydpi = res_dir / "mipmap-anydpi-v26"
    anydpi.mkdir(parents=True, exist_ok=True)
    adaptive_xml = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background" />
    <foreground android:drawable="@mipmap/ic_launcher_foreground" />
</adaptive-icon>
"""
    (anydpi / "ic_launcher.xml").write_text(adaptive_xml, encoding="utf-8")
    (anydpi / "ic_launcher_round.xml").write_text(adaptive_xml, encoding="utf-8")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--cloudflared", required=True)
    parser.add_argument("--output-apk", required=True)
    args = parser.parse_args()

    android_jar, build_tools, target_sdk = find_sdk()
    aapt2 = build_tools / "aapt2"
    d8 = build_tools / "d8"
    zipalign = build_tools / "zipalign"
    apksigner = build_tools / "apksigner"

    repo_root = Path(__file__).resolve().parent
    src_root = repo_root / "src"
    cloudflared_bin = Path(args.cloudflared).resolve()
    output_apk = Path(args.output_apk).resolve()

    with tempfile.TemporaryDirectory(prefix="mobile_server_build_") as tmp:
        work = Path(tmp)
        res_dir = work / "res"
        values_dir = res_dir / "values"
        values_dir.mkdir(parents=True, exist_ok=True)

        generate_minimalist_icon(res_dir)

        (values_dir / "strings.xml").write_text(
            '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n    <string name="app_name">Mobile Server</string>\n</resources>\n',
            encoding="utf-8",
        )
        (values_dir / "colors.xml").write_text(
            '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n    <color name="ic_launcher_background">#000000</color>\n</resources>\n',
            encoding="utf-8",
        )
        (values_dir / "styles.xml").write_text(
            """<?xml version="1.0" encoding="utf-8"?>
<resources>
    <style name="AppTheme" parent="android:Theme.DeviceDefault.NoActionBar">
        <item name="android:windowBackground">@android:color/black</item>
        <item name="android:statusBarColor">@android:color/black</item>
        <item name="android:navigationBarColor">@android:color/black</item>
    </style>
</resources>
""",
            encoding="utf-8",
        )

        manifest_xml = """<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="com.onebit.mobileserver"
    android:versionCode="1"
    android:versionName="1.0.0">

    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />

    <application
        android:label="@string/app_name"
        android:icon="@mipmap/ic_launcher"
        android:roundIcon="@mipmap/ic_launcher_round"
        android:theme="@style/AppTheme"
        android:extractNativeLibs="true"
        android:usesCleartextTraffic="true"
        android:allowBackup="true">

        <activity
            android:name=".MainActivity"
            android:exported="true"
            android:screenOrientation="portrait"
            android:windowSoftInputMode="adjustResize">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>

        <service
            android:name=".ServerService"
            android:exported="false"
            android:foregroundServiceType="specialUse">
            <property
                android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
                android:value="Local HTTP folder server and Cloudflare Tunnel client" />
        </service>
    </application>
</manifest>
"""
        manifest_path = work / "AndroidManifest.xml"
        manifest_path.write_text(manifest_xml, encoding="utf-8")

        compiled_res = work / "compiled_res.zip"
        gen_java = work / "gen_java"
        gen_java.mkdir(parents=True, exist_ok=True)
        unsigned_apk = work / "unsigned.apk"

        run([aapt2, "compile", "--dir", str(res_dir), "-o", str(compiled_res)])
        run([
            aapt2, "link",
            "-o", str(unsigned_apk),
            "-I", str(android_jar),
            "--manifest", str(manifest_path),
            "--java", str(gen_java),
            "--min-sdk-version", "24",
            "--target-sdk-version", str(target_sdk),
            "--version-code", "1",
            "--version-name", "1.0.0",
            "--auto-add-overlay",
            str(compiled_res),
        ])

        classes_dir = work / "classes"
        classes_dir.mkdir(parents=True, exist_ok=True)
        java_files = [str(p) for p in src_root.rglob("*.java")] + [str(p) for p in gen_java.rglob("*.java")]
        run([
            "javac",
            "-source", "11",
            "-target", "11",
            "-classpath", str(android_jar),
            "-d", str(classes_dir),
            *java_files,
        ])

        dex_dir = work / "dex"
        dex_dir.mkdir(parents=True, exist_ok=True)
        class_files = [str(p) for p in classes_dir.rglob("*.class")]
        run([
            d8,
            "--lib", str(android_jar),
            "--min-api", "24",
            "--output", str(dex_dir),
            *class_files,
        ])

        # Add classes.dex and lib/arm64-v8a/libcloudflared.so (deflated for smaller APK; extractNativeLibs=true extracts it)
        with zipfile.ZipFile(unsigned_apk, "a", compression=zipfile.ZIP_DEFLATED) as apk_zip:
            for dex_file in sorted(dex_dir.glob("*.dex")):
                apk_zip.write(dex_file, arcname=dex_file.name)
            apk_zip.write(cloudflared_bin, arcname="lib/arm64-v8a/libcloudflared.so", compress_type=zipfile.ZIP_DEFLATED)

        aligned_apk = work / "aligned.apk"
        run([zipalign, "-p", "-f", "4", str(unsigned_apk), str(aligned_apk)])

        keystore = work / "release.jks"
        run([
            "keytool", "-genkeypair", "-v",
            "-keystore", str(keystore),
            "-keyalg", "RSA",
            "-keysize", "2048",
            "-validity", "10000",
            "-alias", "mobileserver",
            "-storepass", "mobileserver1bit",
            "-keypass", "mobileserver1bit",
            "-dname", "CN=Mobile Server, OU=1bit, O=1bit.sbs, L=Web, ST=Web, C=US",
        ])

        output_apk.parent.mkdir(parents=True, exist_ok=True)
        run([
            apksigner, "sign",
            "--ks", str(keystore),
            "--ks-pass", "pass:mobileserver1bit",
            "--key-pass", "pass:mobileserver1bit",
            "--ks-key-alias", "mobileserver",
            "--v1-signing-enabled", "true",
            "--v2-signing-enabled", "true",
            "--v3-signing-enabled", "true",
            "--out", str(output_apk),
            str(aligned_apk),
        ])
        run([apksigner, "verify", str(output_apk)])
        print(f"SUCCESS: {output_apk} ({output_apk.stat().st_size} bytes)", flush=True)


if __name__ == "__main__":
    main()
