\getenv app_password EBOOK_DB_PASSWORD
CREATE ROLE ebook LOGIN PASSWORD :'app_password';
ALTER DATABASE ebook OWNER TO ebook;
