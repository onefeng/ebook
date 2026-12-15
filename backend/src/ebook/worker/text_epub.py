"""Stream plain text into EPUB 2, keeping the Android novel reader's XHTML layout."""

import re
from html import escape
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile

from ebook.models import Book

_INVALID = re.compile(r"[\x00-\x08\x0b\x0c\x0e-\x1f\ufffe\uffff]")
_HEADING = re.compile(
    r"^(第[零〇一二两三四五六七八九十百千万廿0-9０-９]{1,12}[章节回卷部集篇]"
    r"|(?:序章?|楔子|引子|终章|尾声|后记|大结局|番外)(?=$|[\s：:])|chapter\s+(?:\d+|[ivxlcdm]+)\b)",
    re.IGNORECASE,
)
_CONTAINER = """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
<rootfiles><rootfile full-path="content.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>"""
_HEADER = """<html xmlns="http://www.w3.org/1999/xhtml" xml:lang="zh">
<head><title>text</title><link rel="stylesheet" type="text/css" href="style.css"/></head>
<body>"""


def xml(text: str) -> str:
    return escape(_INVALID.sub("", text), quote=False)


def _write(src: Path, dest: Path, book: Book, encoding: str):
    manifest, spine, nav = [], [], []
    title = xml(book.title)
    uid = f"urn:uuid:{book.id}"
    with (
        ZipFile(dest, "w", ZIP_DEFLATED, compresslevel=2) as z,
        src.open(encoding=encoding) as stream,
    ):
        z.writestr("mimetype", "application/epub+zip", compress_type=ZIP_STORED)
        z.writestr("META-INF/container.xml", _CONTAINER)
        z.writestr(
            "style.css",
            "p{text-indent:2em;line-height:1.6;margin:0 0 .45em}.heading{text-indent:0;font-size:1.3em;font-weight:bold}",
        )

        def page_name():
            return f"index_split_{len(spine):03d}.html"

        paragraphs = []

        def flush():
            name = page_name()
            ident = f"s{len(spine)}"
            z.writestr(name, _HEADER + "\n".join(paragraphs) + "</body></html>")
            manifest.append(
                f'<item id="{ident}" href="{name}" media-type="application/xhtml+xml"/>'
            )
            spine.append(f'<itemref idref="{ident}"/>')
            paragraphs.clear()

        size = 0
        # Bound allocations even if the source has no line breaks.
        while raw := stream.readline(65536):
            line = raw.strip()
            if not line:
                continue
            if size >= 128 * 1024:
                flush()
                size = 0
            attrs = ""
            if len(nav) < 20000 and (match := _HEADING.match(line)):
                label = xml(line if len(line) <= 60 else match[0])
                n = len(nav) + 1
                attrs = f' id="c{n}" class="heading"'
                nav.append(
                    f'<navPoint id="n{n}" playOrder="{n}"><navLabel><text>{label}</text></navLabel><content src="{page_name()}#c{n}"/></navPoint>'
                )
            paragraph = f"<p{attrs}>{xml(line)}</p>"
            paragraphs.append(paragraph)
            size += len(paragraph.encode())
        if paragraphs:
            flush()
        if not spine:
            raise ValueError("文本无正文")
        if not nav:
            nav.append(
                f'<navPoint id="n1" playOrder="1"><navLabel><text>{title}</text></navLabel><content src="index_split_000.html"/></navPoint>'
            )
        z.writestr(
            "toc.ncx",
            f"""<ncx xmlns="http://www.daisy.org/z3986/2005/ncx/" version="2005-1">
<head><meta name="dtb:uid" content="{uid}"/><meta name="dtb:depth" content="1"/>
<meta name="dtb:totalPageCount" content="0"/><meta name="dtb:maxPageNumber" content="0"/></head>
<docTitle><text>{title}</text></docTitle><navMap>{"".join(nav)}</navMap></ncx>""",
        )
        author = f"<dc:creator>{xml(book.author)}</dc:creator>" if book.author else ""
        z.writestr(
            "content.opf",
            f"""<package xmlns="http://www.idpf.org/2007/opf" version="2.0" unique-identifier="uid">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:identifier id="uid">{uid}</dc:identifier><dc:title>{title}</dc:title>{author}<dc:language>zh</dc:language>
</metadata><manifest><item id="toc" href="toc.ncx" media-type="application/x-dtbncx+xml"/>
<item id="css" href="style.css" media-type="text/css"/>{"".join(manifest)}</manifest>
<spine toc="toc">{"".join(spine)}</spine></package>""",
        )


def write_epub(src: Path, dest: Path, book: Book):
    try:
        _write(src, dest, book, "utf-8-sig")
    except UnicodeDecodeError:
        _write(src, dest, book, "gb18030")
