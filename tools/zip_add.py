#!/usr/bin/env python3
"""Append files to a zip (APK) the way `zip -q -X -D` does in build.sh: file name only, deflated,
1980-01-01 timestamp, mode 644, no extra fields. Used where no `zip` binary exists (Git Bash).

    python3 tools/zip_add.py <archive.apk> <file>...
"""
import sys
import zipfile
from pathlib import Path


def main(argv):
    if len(argv) < 3:
        sys.exit(__doc__)
    with zipfile.ZipFile(argv[1], "a") as archive:
        for name in argv[2:]:
            path = Path(name)
            info = zipfile.ZipInfo(path.name, date_time=(1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            info.external_attr = 0o100644 << 16
            archive.writestr(info, path.read_bytes(), compresslevel=6)


if __name__ == "__main__":
    main(sys.argv)
