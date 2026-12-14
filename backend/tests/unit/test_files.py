import io
import zipfile

import pytest
from fastapi import HTTPException, UploadFile

from ebook.core.config import settings
from ebook.storage import path, save, validate
from ebook.worker.converters import ConversionError, archive, execute


@pytest.mark.parametrize("tool", ["ebook-convert", "ebook-meta"])
async def test_missing_calibre(tool, monkeypatch, tmp_path):
    monkeypatch.setenv("PATH", str(tmp_path))
    with pytest.raises(ConversionError, match=rf"{tool}.*Calibre.*PATH"):
        await execute(tool, "--version")


def test_invalid(tmp_path, monkeypatch):
    monkeypatch.setattr(settings, "data_dir", tmp_path)
    monkeypatch.setattr(settings, "max_upload_mb", 1)
    with pytest.raises(ValueError):
        path("books/../../oops")
    with pytest.raises(HTTPException):
        validate(b"fake", "pdf", "application/pdf")
    with pytest.raises(HTTPException):
        save(UploadFile(io.BytesIO(b"x" * 1048577)), "books/demo/original.txt", "txt")
    assert not list((tmp_path / "tmp").iterdir())
    file = tmp_path / "x.epub"
    with zipfile.ZipFile(file, "w") as z:
        z.writestr("../escape", "bad")
    with pytest.raises(ConversionError):
        archive(file)
