import asyncio
import logging

from sqlalchemy import func
from sqlalchemy.dialects.postgresql import insert

from ebook.core.logging import configure
from ebook.db.session import sessions
from ebook.models import Heartbeat
from ebook.worker.jobs import once


async def heartbeat():
    async with sessions.begin() as db:
        await db.execute(
            insert(Heartbeat)
            .values(name="conversion", seen_at=func.now())
            .on_conflict_do_update(
                index_elements=["name"], set_={"seen_at": func.now()}
            )
        )


async def loop(beat=False):
    while True:
        try:
            if beat:
                await heartbeat()
            elif await once():
                continue
        except Exception as exc:  # noqa: BLE001
            logging.getLogger("ebook").error("worker failure=%s", type(exc).__name__)
        await asyncio.sleep(10 if beat else 1)


async def main():
    await asyncio.gather(loop(), loop(True))


def run():
    configure()
    asyncio.run(main())
