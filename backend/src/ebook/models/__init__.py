from datetime import datetime
from typing import ClassVar
from uuid import UUID, uuid4

from sqlalchemy import (
    BigInteger,
    CheckConstraint,
    DateTime,
    ForeignKey,
    Index,
    func,
    text,
)
from sqlalchemy.dialects.postgresql import JSONB
from sqlalchemy.orm import DeclarativeBase, Mapped, mapped_column


class Base(DeclarativeBase):
    type_annotation_map: ClassVar = {datetime: DateTime(timezone=True)}


class Entity:
    id: Mapped[UUID] = mapped_column(primary_key=True, default=uuid4)
    created_at: Mapped[datetime] = mapped_column(server_default=func.now())


class Updated:
    updated_at: Mapped[datetime] = mapped_column(
        server_default=func.now(), onupdate=func.now()
    )


class Admin(Entity, Updated, Base):
    __tablename__ = "admins"
    __table_args__ = (Index("single_admin", text("(1)"), unique=True),)
    username: Mapped[str] = mapped_column(unique=True)
    password_hash: Mapped[str]
    last_login_at: Mapped[datetime | None]


class Book(Entity, Updated, Base):
    __tablename__ = "books"
    __table_args__ = (
        Index("books_created", "created_at"),
        CheckConstraint("status in ('pending','processing','ready','failed')"),
        CheckConstraint(
            "status != 'ready' or (reading_format is not null and reading_path is not null and sha256 is not null and file_size is not null and mime_type is not null)"
        ),
    )
    title: Mapped[str] = mapped_column(index=True)
    author: Mapped[str | None]
    description: Mapped[str | None]
    status: Mapped[str] = mapped_column(index=True, default="pending")
    source_format: Mapped[str]
    reading_format: Mapped[str | None]
    original_filename: Mapped[str]
    original_path: Mapped[str]
    reading_path: Mapped[str | None]
    cover_path: Mapped[str | None]
    mime_type: Mapped[str | None]
    file_size: Mapped[int | None] = mapped_column(BigInteger)
    sha256: Mapped[str | None]
    error_message: Mapped[str | None]
    deleted_at: Mapped[datetime | None]


class Progress(Updated, Base):
    __tablename__ = "reading_progress"
    __table_args__ = (CheckConstraint("total_progression between 0 and 1"),)
    book_id: Mapped[UUID] = mapped_column(
        ForeignKey("books.id", ondelete="CASCADE"), primary_key=True
    )
    locator: Mapped[dict] = mapped_column(JSONB)
    total_progression: Mapped[float]


class Job(Entity, Base):
    __tablename__ = "conversion_jobs"
    __table_args__ = (Index("job_queue", "status", "available_at"),)
    book_id: Mapped[UUID] = mapped_column(
        ForeignKey("books.id", ondelete="CASCADE"), index=True
    )
    job_type: Mapped[str]
    status: Mapped[str] = mapped_column(default="queued")
    attempts: Mapped[int] = mapped_column(default=0)
    available_at: Mapped[datetime] = mapped_column(server_default=func.now())
    locked_at: Mapped[datetime | None]
    last_error: Mapped[str | None]
    finished_at: Mapped[datetime | None]


class Heartbeat(Base):
    __tablename__ = "worker_heartbeat"
    name: Mapped[str] = mapped_column(primary_key=True)
    seen_at: Mapped[datetime]
