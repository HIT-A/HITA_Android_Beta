"""仅在内存或临时目录中使用，不代表实际的 Release。"""

import hashlib

from tools.check_apk import SUMS
from tools.check_manifest import REPO, validate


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


def published_record(document):
    release = validate(document)
    snapshot = {
        "id": 21, "url": "https://api.github.com/repos/HIT-A/HITA_Android_Beta/releases/21",
        "tag_name": release.tag, "draft": False, "prerelease": True,
        "published_at": release.published_at, "body": "发布说明", "assets": [],
    }
    files = {
        SUMS: f"{release.sha256}  {release.filename}\n".encode("ascii"),
        release.filename: b"sample artifact",
    }
    for name, data in files.items():
        snapshot["assets"].append({
            "name": name, "state": "uploaded", "size": len(data),
            "digest": "sha256:" + hashlib.sha256(data).hexdigest(),
            "browser_download_url": f"{REPO}/releases/download/{release.tag}/{name}",
        })
    return snapshot, files
