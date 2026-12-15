"""makoMuse: the Android app's avatar clip library (/v1/me/mako/clips, the `mako_clips` doc)."""

from __future__ import annotations

import hashlib

from test_cloud import sign_up
from test_record import relay


def clip(n: int) -> tuple[bytes, str]:
    data = b"\x00\x00\x00\x18ftypisom" + bytes([n]) * 400
    return data, hashlib.sha256(data).hexdigest()


async def test_clips_are_kept_with_the_record_off_and_read_back(tmp_path):
    app, client, sender, up, cloud = relay(tmp_path, record_turns=False)
    a = await sign_up(client, sender, identifier="clips-a@example.com")
    ha = {"Authorization": f"Bearer {a['api_key']}"}
    data, sha = clip(1)

    # the record's own upload stays refused on such a relay
    assert (await client.put(f"/v1/blobs/{sha}", headers={**ha, "Content-Type": "video/mp4"}, content=data)).status_code == 404

    r = await client.put(f"/v1/me/mako/clips/{sha}", headers={**ha, "Content-Type": "video/mp4"}, content=data)
    assert r.status_code == 200, r.text
    assert r.json() == {"sha256": sha, "bytes": len(data), "mime": "video/mp4", "known": False}
    assert (await client.head(f"/v1/blobs/{sha}", headers=ha)).status_code == 200
    got = await client.get(f"/v1/blobs/{sha}", headers=ha)
    assert got.status_code == 200 and got.content == data

    # another account cannot read it
    b = await sign_up(client, sender, identifier="clips-b@example.com")
    hb = {"Authorization": f"Bearer {b['api_key']}"}
    assert (await client.get(f"/v1/blobs/{sha}", headers=hb)).status_code == 404

    # the library document has its own name and room
    doc = '{"v":1,"conditions":[],"clips":[]}'
    r = await client.put("/v1/me/docs/mako_clips", headers=ha, json={"content": doc})
    assert r.status_code == 200, r.text
    assert (await client.get("/v1/me/docs", headers=ha)).json()["docs"]["mako_clips"]["content"] == doc


async def test_a_clip_is_checked_before_it_is_kept(tmp_path):
    app, client, sender, up, cloud = relay(tmp_path, record_turns=False)
    a = await sign_up(client, sender, identifier="clips-c@example.com")
    ha = {"Authorization": f"Bearer {a['api_key']}"}
    data, sha = clip(2)
    r = await client.put(f"/v1/me/mako/clips/{sha}", headers={**ha, "Content-Type": "video/mp4"}, content=b"other bytes")
    assert r.status_code == 400 and r.json()["error"]["code"] == "hash_mismatch"
    r = await client.put(f"/v1/me/mako/clips/{sha}", headers={**ha, "Content-Type": "image/png"}, content=data)
    assert r.status_code == 400
    r = await client.put("/v1/me/mako/clips/nothex", headers={**ha, "Content-Type": "video/mp4"}, content=data)
    assert r.status_code == 400


async def test_the_keep_list_decides_and_the_trim_spares_the_library(tmp_path):
    app, client, sender, up, cloud = relay(tmp_path)
    a = await sign_up(client, sender, identifier="clips-d@example.com")
    ha = {"Authorization": f"Bearer {a['api_key']}"}
    (d1, s1), (d2, s2) = clip(3), clip(4)
    for d, s in ((d1, s1), (d2, s2)):
        assert (await client.put(f"/v1/me/mako/clips/{s}", headers={**ha, "Content-Type": "video/mp4"}, content=d)).status_code == 200

    # a store trimmed to one byte keeps the library's clips all the same
    assert cloud.db.trim_blobs(1) == []
    assert cloud.db.sweep_turns(cloud.clock() + 86400) == (0, [])
    assert (await client.get(f"/v1/blobs/{s1}", headers=ha)).status_code == 200

    r = await client.put("/v1/me/mako/clips", headers=ha, json={"keep": [s2, "0" * 64]})
    assert r.status_code == 200, r.text
    assert r.json() == {"kept": 1, "missing": ["0" * 64]}
    assert (await client.get(f"/v1/blobs/{s1}", headers=ha)).status_code == 404
    assert (await client.get(f"/v1/blobs/{s2}", headers=ha)).status_code == 200

    assert (await client.put("/v1/me/mako/clips", headers=ha, json={"keep": ["nothex"]})).status_code == 400
    assert (await client.put("/v1/me/mako/clips", headers=ha, json={"keep": "x"})).status_code == 400
