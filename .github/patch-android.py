"""Fixes the Android project that dx generates: version, signing, cleartext traffic to the home-network
server, and the window theme (dark/light bars instead of the default light theme with a white flash)."""
import os, re, sys

gradle, code, name, keystore = sys.argv[1], sys.argv[2], sys.argv[3], os.path.abspath(sys.argv[4])
main = os.path.join(os.path.dirname(os.path.abspath(gradle)), "src", "main")

# ---- version and signing
s = open(gradle).read()
s = re.sub(r"versionCode = \d+", f"versionCode = {int(code)}", s)
s = re.sub(r'versionName = "[^"]*"', f'versionName = "{name}"', s)
signing = f'''
    signingConfigs {{
        create("aurel") {{
            storeFile = file("{keystore}")
            storePassword = "aurelkey"
            keyAlias = "aurel"
            keyPassword = "aurelkey"
        }}
    }}
    buildTypes {{'''
if 'create("aurel")' not in s:
    s = s.replace("\n    buildTypes {", signing, 1)
    s = s.replace('getByName("release") {', 'getByName("release") {\n            signingConfig = signingConfigs.getByName("aurel")', 1)
open(gradle, "w").write(s)

# ---- cleartext HTTP: the server is on the home network (192.168.x.x, 10.x.x.x ...), which a domain list cannot
# name. dx only allows 127.0.0.1, so every request to the server would be blocked by Android.
nsc = os.path.join(main, "res", "xml", "network_security_config.xml")
os.makedirs(os.path.dirname(nsc), exist_ok=True)
open(nsc, "w").write('''<?xml version="1.0" encoding="utf-8"?>
<network-security-config>
    <base-config cleartextTrafficPermitted="true">
        <trust-anchors>
            <certificates src="system" />
        </trust-anchors>
    </base-config>
</network-security-config>
''')

# ---- window theme: dark by default, light bars in light mode (the app draws its own theme inside)
def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    open(path, "w").write(text)

write(os.path.join(main, "res", "values", "styles.xml"), '''<resources>
    <style name="AppTheme" parent="@style/Theme.AppCompat.DayNight.NoActionBar">
        <item name="android:windowBackground">@color/aurel_bg</item>
        <item name="android:statusBarColor">@color/aurel_bg</item>
        <item name="android:navigationBarColor">@color/aurel_nav</item>
        <item name="android:windowLightStatusBar">true</item>
        <item name="android:windowLightNavigationBar">true</item>
    </style>
</resources>
''')
write(os.path.join(main, "res", "values-night", "styles.xml"), '''<resources>
    <style name="AppTheme" parent="@style/Theme.AppCompat.DayNight.NoActionBar">
        <item name="android:windowBackground">@color/aurel_bg</item>
        <item name="android:statusBarColor">@color/aurel_bg</item>
        <item name="android:navigationBarColor">@color/aurel_nav</item>
        <item name="android:windowLightStatusBar">false</item>
        <item name="android:windowLightNavigationBar">false</item>
    </style>
</resources>
''')
write(os.path.join(main, "res", "values", "aurel_colors.xml"), '''<resources>
    <color name="aurel_bg">#FFF4F5F7</color>
    <color name="aurel_nav">#FFFFFFFF</color>
</resources>
''')
write(os.path.join(main, "res", "values-night", "aurel_colors.xml"), '''<resources>
    <color name="aurel_bg">#FF07080B</color>
    <color name="aurel_nav">#FF111319</color>
</resources>
''')
print(f"patched {gradle}: versionCode {code}, versionName {name}; cleartext allowed; dark/light window theme")
