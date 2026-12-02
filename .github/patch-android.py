"""Sets the version and the signing key on the Gradle project dx generates (dx writes versionCode = 1)."""
import os, re, sys

path, code, name, keystore = sys.argv[1], sys.argv[2], sys.argv[3], os.path.abspath(sys.argv[4])
s = open(path).read()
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
s = s.replace("\n    buildTypes {", signing, 1)
s = s.replace('getByName("release") {', 'getByName("release") {\n            signingConfig = signingConfigs.getByName("aurel")', 1)
open(path, "w").write(s)
print(f"patched {path}: versionCode {code}, versionName {name}")
