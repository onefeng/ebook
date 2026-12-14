import json
import logging

from ebook.core.config import settings


class Json(logging.Formatter):
    def format(self, record):
        return json.dumps(
            dict(
                level=record.levelname,
                message=record.getMessage(),
                **getattr(record, "fields", {}),
            ),
            ensure_ascii=False,
        )


def configure():
    handler = logging.StreamHandler()
    if settings.production:
        handler.setFormatter(Json())
    logger = logging.getLogger("ebook")
    logger.handlers = [handler]
    logger.propagate = False
    logger.setLevel(settings.log_level)
