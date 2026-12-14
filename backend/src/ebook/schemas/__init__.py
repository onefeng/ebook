from datetime import datetime
from uuid import UUID

from pydantic import BaseModel, ConfigDict, Field

from ebook.models import Book


class Position(BaseModel):
    locator: dict
    total_progression: float = Field(ge=0, le=1)


class Saved(Position):
    model_config = ConfigDict(from_attributes=True)
    updated_at: datetime
    book_id: UUID


class Details(BaseModel):
    id: UUID
    title: str
    author: str | None
    description: str | None
    format: str
    cover_url: str | None
    download_url: str
    file_size: int
    sha256: str
    updated_at: datetime
    progress: Saved | None

    @classmethod
    def build(cls, b: Book, p):
        base = f"/api/v1/books/{b.id}"
        assert b.reading_format and b.sha256 and b.file_size
        return cls(
            id=b.id,
            title=b.title,
            author=b.author,
            description=b.description,
            format=b.reading_format,
            cover_url=base + "/cover" if b.cover_path else None,
            download_url=base + "/download",
            file_size=b.file_size,
            sha256=b.sha256,
            updated_at=b.updated_at,
            progress=Saved.model_validate(p) if p else None,
        )


class Edit(BaseModel):
    title: str | None = None
    author: str | None = None
    description: str | None = None
