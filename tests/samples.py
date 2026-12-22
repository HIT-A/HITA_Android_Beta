"""仅在内存或临时目录中使用，不代表实际的 Release。"""

import hashlib


def paused():
    return {
        "schemaVersion": 1,
        "channel": "beta",
        "applicationId": "cn.limpu.hita",
        "enabled": False,
        "release": None,
    }


def candidate(version="3.3.7-beta.10", content=b"sample artifact"):
    filename = f"HITA_v{version}.apk"
    return {
        **paused(),
        "enabled": True,
        "release": {
            "versionName": version,
            "versionCode": 2026122201,
            "sizeBytes": len(content),
            "downloadUrl": (
                f"https://github.com/HIT-A/HITA_Android_Beta/releases/download/v{version}/{filename}"
            ),
            "sha256": hashlib.sha256(content).hexdigest(),
            "sourceCommit": "abc12345" * 5,
            "publishedAt": "2026-12-22T00:00:00Z",
        },
    }
