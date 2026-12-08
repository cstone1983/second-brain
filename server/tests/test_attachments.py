import base64
import io
import json
import os
import shutil
import subprocess

import pytest
from PIL import Image

from conftest import token


def jpeg_bytes(color=(200, 30, 30), size=(800, 600)):
    b = io.BytesIO()
    Image.new("RGB", size, color).save(b, "JPEG")
    return b.getvalue()


def test_upload_creates_capture_and_thumbnail(chris, n8n):
    data = jpeg_bytes()
    r = n8n.c.post("/attachments/upload", headers=n8n.h,
                   files={"file": ("filter.jpg", data, "image/jpeg")},
                   data={"caption": "Fridge filter label", "source": "telegram"})
    assert r.status_code == 200, r.text
    out = r.json()
    a, e = out["attachment"], out["entry"]
    assert out["duplicate"] is False
    assert e["type"] == "capture" and e["source"] == "telegram" and e["title"] == "Fridge filter label"
    assert a["entry_id"] == e["id"] and a["mime_type"] == "image/jpeg" and a["thumbnail_path"]
    assert a["extraction_status"] == "pending" and a["review_status"] == "unreviewed"
    t = chris.get("/attachments/%s/thumb" % a["id"])
    assert t.status_code == 200 and t.headers["content-type"] == "image/jpeg"
    assert Image.open(io.BytesIO(t.content)).size[0] <= 512
    f = chris.get("/attachments/%s/file" % a["id"])
    assert f.content == data
    # same bytes again: no second copy
    r2 = n8n.c.post("/attachments/upload", headers=n8n.h, files={"file": ("again.jpg", data, "image/jpeg")})
    assert r2.json()["duplicate"] is True and r2.json()["attachment"]["id"] == a["id"]
    detail = chris.get("/entries/%s" % e["id"]).json()
    assert [x["id"] for x in detail["attachments"]] == [a["id"]]


def test_upload_json_to_asset(claude, chris):
    asset = chris.post("/assets", {"name": "Furnace"}).json()
    data = jpeg_bytes((10, 200, 10))
    r = claude.post("/attachments/upload-json", {"data_base64": base64.b64encode(data).decode(),
                                                 "filename": "plate.jpg", "asset_id": asset["id"],
                                                 "description": "Rating plate"})
    assert r.status_code == 200, r.text
    assert r.json()["entry"] is None and r.json()["attachment"]["asset_id"] == asset["id"]
    assert r.json()["attachment"]["review_status"] == "reviewed"
    assert claude.post("/attachments/upload-json", {"data_base64": "!!notbase64", "filename": "x"}).status_code == 400
    assert claude.post("/attachments/upload-json", {"data_base64": base64.b64encode(b"x").decode(),
                                                    "entry_id": "00000000-0000-0000-0000-000000000000"}).status_code == 404


@pytest.mark.skipif(not shutil.which("pdftotext"), reason="poppler-utils not installed")
def test_pdf_text_extraction(chris):
    from homebrain_api import extract
    pdf = make_pdf("Model WX-9000 Serial 77Q")
    r = chris.c.post("/attachments/upload", headers=chris.h, files={"file": ("manual.pdf", pdf, "application/pdf")})
    a = r.json()["attachment"]
    assert a["mime_type"] == "application/pdf"
    extract.run_once(limit=50)
    hits = chris.get("/search", params={"q": "WX-9000"}).json()["items"]
    assert any(h["id"] == a["id"] for h in hits)


def test_parse_reply():
    from homebrain_api.extract import parse_reply
    assert parse_reply('{"description": "a label", "text": ["A1", "B2"]}') == {"description": "a label", "text": "A1\nB2"}
    assert parse_reply("not json")["text"] == "not json"


def make_pdf(text):
    """A tiny valid one-page PDF with a text layer."""
    stream = ("BT /F1 18 Tf 50 700 Td (%s) Tj ET" % text).encode()
    objs = [
        b"<< /Type /Catalog /Pages 2 0 R >>",
        b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>",
        b"<< /Length %d >>\nstream\n" % len(stream) + stream + b"\nendstream",
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
    ]
    out = io.BytesIO()
    out.write(b"%PDF-1.4\n")
    offsets = []
    for i, o in enumerate(objs, 1):
        offsets.append(out.tell())
        out.write(b"%d 0 obj\n" % i + o + b"\nendobj\n")
    xref = out.tell()
    out.write(b"xref\n0 %d\n0000000000 65535 f \n" % (len(objs) + 1))
    for off in offsets:
        out.write(b"%010d 00000 n \n" % off)
    out.write(b"trailer\n<< /Size %d /Root 1 0 R >>\nstartxref\n%d\n%%%%EOF\n" % (len(objs) + 1, xref))
    return out.getvalue()
