from pathlib import Path

from pydantic import Field, SecretStr, model_validator
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    model_config = SettingsConfigDict(
        env_prefix="EBOOK_", env_file=".env", extra="ignore"
    )
    env: str = "development"
    database_url: SecretStr
    session_secret: SecretStr
    reader_api_token: SecretStr
    allowed_hosts: str = "localhost,127.0.0.1"
    data_dir: Path = Path("data")
    max_upload_mb: int = Field(200, gt=0)
    conversion_timeout_seconds: int = Field(300, gt=0)
    log_level: str = "INFO"
    host: str = "127.0.0.1"
    port: int = 8000

    @property
    def production(self):
        return self.env == "production"

    @model_validator(mode="after")
    def check_config(self):
        if self.env not in {"development", "production", "test"}:
            raise ValueError("Invalid environment")
        keys = [
            v.get_secret_value() for v in (self.session_secret, self.reader_api_token)
        ]
        if any(not v.strip() for v in keys) or keys[0] == keys[1]:
            raise ValueError("Distinct secrets required")
        if self.production and (
            any(len(v) < 32 or v.startswith("change-me") for v in keys)
            or "*" in self.allowed_hosts
        ):
            raise ValueError("Configure strong secrets and explicit hosts")
        return self


settings = Settings()
