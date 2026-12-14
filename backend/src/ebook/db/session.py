from sqlalchemy.ext.asyncio import async_sessionmaker, create_async_engine

from ebook.core.config import settings

engine = create_async_engine(
    settings.database_url.get_secret_value(), pool_pre_ping=True
)
sessions = async_sessionmaker(engine, expire_on_commit=False)


async def database():
    async with sessions() as session:
        yield session
