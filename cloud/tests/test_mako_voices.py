"""makoMuse: the Android app's Piper voices (/v1/me/mako/voices, the `mako_voices` doc)."""

from __future__ import annotations

import hashlib

from test_cloud import sign_up
from test_record import relay


def voice(n: int) -> tuple[bytes, str]:
    data = b"\x08\x07\x12\x04onnx" + bytes([n]) * 300
    return data, hashlib.sha256(data).hexdigest()


async def test_voices_are_kept_with_the_record_off_and_read_back(tmp_path):
    app, client, sender, up, cloud = relay(tmp_path, record_turns=False)
    a = await sign_up(client, sender, identifier="voices-a@example.com")
    ha = {"Authorization": f"Bearer {a['api_key']}"}
    data, sha = voice(1)

    r = await client.put(f"/v1/me/mako/voices/{sha}", headers={**ha, "Content-Type": "application/octet-stream"}, content=data)
    assert r.status_code == 200, r.text
    assert r.json() == {"sha256": sha, "bytes": len(data), "mime": "application/octet-stream", "known": False}
    got = await client.get(f"/v1/blobs/{sha}", headers=ha)
    assert got.status_code == 200 and got.content == data

    # another account cannot read it
    b = await sign_up(client, sender, identifier="voices-b@example.com")
    hb = {"Authorization": f"Bearer {b['api_key']}"}
    assert (await client.get(f"/v1/blobs/{sha}", headers=hb)).status_code == 404

    doc = '{"v":2,"voices":[]}'
    r = await client.put("/v1/me/docs/mako_voices", headers=ha, json={"content": doc})
    assert r.status_code == 200, r.text
    assert (await client.get("/v1/me/docs", headers=ha)).json()["docs"]["mako_voices"]["content"] == doc


async def test_a_voice_is_checked_before_it_is_kept(tmp_path):
    app, client, sender, up, cloud = relay(tmp_path, record_turns=False)
    a = await sign_up(client, sender, identifier="voices-c@example.com")
    ha = {"Authorization": f"Bearer {a['api_key']}"}
    data, sha = voice(2)
    r = await client.put(f"/v1/me/mako/voices/{sha}", headers={**ha, "Content-Type": "application/octet-stream"}, content=b"other")
    assert r.status_code == 400 and r.json()["error"]["code"] == "hash_mismatch"
    r = await client.put(f"/v1/me/mako/voices/{sha}", headers={**ha, "Content-Type": "video/mp4"}, content=data)
    assert r.status_code == 400


async def test_voice_and_clip_keep_lists_are_apart_and_the_trim_spares_voices(tmp_path):
    app, client, sender, up, cloud = relay(tmp_path)
    a = await sign_up(client, sender, identifier="voices-d@example.com")
    ha = {"Authorization": f"Bearer {a['api_key']}"}
    (d1, s1), (d2, s2) = voice(3), voice(4)
    for d, s in ((d1, s1), (d2, s2)):
        r = await client.put(f"/v1/me/mako/voices/{s}", headers={**ha, "Content-Type": "application/json"}, content=d)
        assert r.status_code == 200

    assert cloud.db.trim_blobs(1) == []
    assert cloud.db.sweep_turns(cloud.clock() + 86400) == (0, [])
    assert (await client.get(f"/v1/blobs/{s1}", headers=ha)).status_code == 200

    # the clip library's keep list leaves the voices alone
    assert (await client.put("/v1/me/mako/clips", headers=ha, json={"keep": []})).status_code == 200
    assert (await client.get(f"/v1/blobs/{s1}", headers=ha)).status_code == 200

    r = await client.put("/v1/me/mako/voices", headers=ha, json={"keep": [s2]})
    assert r.status_code == 200, r.text
    assert r.json() == {"kept": 1, "missing": []}
    assert (await client.get(f"/v1/blobs/{s1}", headers=ha)).status_code == 404
    assert (await client.get(f"/v1/blobs/{s2}", headers=ha)).status_code == 200
